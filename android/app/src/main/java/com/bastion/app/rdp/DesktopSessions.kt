package com.bastion.app.rdp

import android.app.Application
import android.net.ConnectivityManager
import android.os.SystemClock
import android.view.Surface
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bastion.app.data.SavedHost
import kotlinx.coroutines.*

internal data class Measurements(val fps: Int, val kib: Long, val seconds: Long, val graphics: Boolean, val codec: Int) {
    val pipeline: String get() = when (codec) {
        0 -> "Raw"
        3 -> "RemoteFX"
        8 -> "ClearCodec"
        9,13 -> "Progressive"
        10 -> "Planar"
        11 -> "H.264 AVC420"
        12 -> "Alpha"
        14,15 -> "H.264 AVC444"
        else -> if (graphics) "RDPGFX" else "GDI"
    }
    val decoder: String get() = when (codec) {
        11,14,15 -> "MediaCodec"
        -1 -> ""
        else -> "software"
    }
}

internal class DesktopSessions(private val app: Application) : AndroidViewModel(app) {
    private val vault = DesktopVault(app)
    private val storage = Dispatchers.IO.limitedParallelism(1)
    val items = mutableStateListOf<DesktopSession>()
    var foreground by mutableStateOf(true)
        private set
    val current get() = items.lastOrNull { it.window.mode != DesktopMode.MINI }

    fun refresh(hosts: List<SavedHost>) {
        items.forEach { session ->
            hosts.firstOrNull { it.id == session.host.id }?.let(session::refresh)
        }
    }

    fun open(host: SavedHost) {
        val existing = items.firstOrNull { it.host.id == host.id }
        if (current === existing && existing != null) return
        current?.minimize()
        if (existing != null) {
            existing.window = existing.window.restore()
        } else {
            val session = DesktopSession(host, app, vault, storage, viewModelScope) { foreground && current === it }
            items.add(session)
            session.load()
        }
    }
    fun background() {
        foreground = false
        items.forEach { it.blur(); it.attach(null) }
    }
    fun resume() {
        foreground = true
        current?.view?.reattach()
    }
    fun dismiss(item: DesktopSession) {
        item.dispose()
        items.remove(item)
    }
    fun remove(host: SavedHost) {
        items.firstOrNull { it.host.id == host.id }?.let(::dismiss)
        viewModelScope.launch(storage + NonCancellable) {
            if (runCatching { vault.remove(host) }.isFailure) withContext(Dispatchers.Main) {
                Toast.makeText(app, "Could not clear desktop storage. Check device storage.", Toast.LENGTH_LONG).show()
            }
        }
    }
    override fun onCleared() { items.forEach { it.dispose() } }
}

internal class DesktopSession(
    host: SavedHost, private val app: Application, private val vault: DesktopVault,
    private val storage: CoroutineDispatcher, private val scope: CoroutineScope,
    private val isActive: (DesktopSession) -> Boolean
) {
    var host by mutableStateOf(host)
        private set
    val interactive get() = !disposed && isActive(this)
    var window by mutableStateOf(DesktopWindow(mode =
        if (app.resources.configuration.screenWidthDp < 560) DesktopMode.MAX else DesktopMode.FLOAT))
    var frame = androidx.compose.ui.geometry.Rect.Zero
    var cursor: Pair<Int,Int>? = null
    var trackpad by mutableStateOf(false)
        private set
    var profile by mutableStateOf(DesktopProfile.default(host))
        private set
    private var stored by mutableStateOf(profile)
    private var manualCheck = false
    val canRestore get() = stored.pin.isNotEmpty() && stored != profile
    var readFailed by mutableStateOf(false)
        private set
    private class Pending(val target: DesktopProfile, val bytes: ByteArray, val saved: Boolean)
    private var pending: Pending? = null
    private var expiry: Job? = null
    var status by mutableStateOf(RdpStatus.SETUP)
        private set
    var busy by mutableStateOf(true)
        private set
    var notice by mutableStateOf("")
    var certificate by mutableStateOf("")
        private set
    var error by mutableIntStateOf(0)
        private set
    var destination by mutableStateOf("")
        private set
    var retryCount by mutableIntStateOf(0)
        private set
    var remote by mutableStateOf(1280 to 720)
        private set
    var measurements by mutableStateOf<Measurements?>(null)
        private set
    var diagnostics by mutableStateOf(false)
    var extended by mutableStateOf(false)
    var view: DesktopView? = null
    private var sink: Surface? = null
    private var id = 0L
    private var job: Job? = null
    private var disposed = false
    private var cancel = false
    private var layout = 0 to 0
    private val metered get() = app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    private val acceptingInput get() = id != 0L && status == RdpStatus.LIVE && !cancel
    val input = RemoteInput({ text ->
        if (acceptingInput) RdpNative.text(id,text)
    }) { op,a,b,c ->
        if (acceptingInput) RdpNative.command(id,op,a,b,c)
    }

    fun refresh(next: SavedHost) {
        if (next.id != host.id || !next.certSha256.equals(host.certSha256, true)) return
        // An open login panel can predate the agent's first snapshot. Only
        // rebase an untouched default. A live desktop keeps its login and pin.
        if (status == RdpStatus.SETUP && !busy && !manualCheck && profile == DesktopProfile.default(host)) {
            profile = DesktopProfile.default(next)
        }
        host = next
    }

    fun connection(form: DesktopProfile) = form.forConnection(profile,host,stored.pin,manualCheck)

    fun togglePointer() {
        val enabled = !trackpad
        trackpad = enabled
        view?.resetPointer()
        profile = profile.copy(trackpad=enabled)
        scope.launch {
            try {
                withContext(storage) {
                    // Read the durable profile here so a one-time login never replaces a saved login.
                    vault.write(host, vault.read(host).copy(trackpad=enabled))
                }
                stored = stored.copy(trackpad=enabled)
            } catch (ex: CancellationException) { throw ex }
            catch (_: Exception) {
                Toast.makeText(app, "Could not save pointer preference.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun blur() { input.blur(); view?.deactivate() }
    fun attach(surface: Surface?) {
        sink = surface
        if (id != 0L) RdpNative.surface(id, surface)
    }
    fun minimize() { blur(); attach(null); window = window.minimize() }
    fun resize(width: Int, height: Int) {
        layout = width to height
        if (id != 0L && status == RdpStatus.LIVE && profile.resolution == Resolution.FIT) {
            val (w,h) = profile.resolution.dimensions(width,height,metered)
            RdpNative.command(id,6,w,h,0)
        }
    }
    fun disconnect() {
        clearPending()
        blur()
        cancel = true
        if (id != 0L) RdpNative.stop(id)
        if (status == RdpStatus.RECONNECTING && id == 0L) job?.cancel()
        status = RdpStatus.CLOSED
    }
    fun dispose() { disposed = true; disconnect(); attach(null); job?.cancel() }
    fun settings() {
        if (!busy) { status = RdpStatus.SETUP; certificate = ""; notice = "" }
    }
    fun restoreLogin() {
        if (busy) return
        profile = stored
        settings()
    }
    // The result of a device challenge can outlive a recreated Activity.
    // Keep its exact destination in this session, never in saved instance state.
    private fun clearPending() {
        expiry?.cancel()
        pending?.bytes?.fill(0)
        pending = null
    }
    fun prepareUnlock(target: DesktopProfile, password: ByteArray, saved: Boolean) {
        clearPending()
        pending = Pending(target,password,saved)
        expiry = scope.launch {
            delay(90_000)
            clearPending()
            notice = "Unlock expired. Try again."
        }
    }
    fun completeUnlock(ok: Boolean) {
        val request = pending ?: return
        pending = null
        expiry?.cancel()
        if (!ok || disposed || status != RdpStatus.SETUP) {
            request.bytes.fill(0)
            notice = "Unlock cancelled. Saved login unchanged."
        } else start(request.target,request.bytes,!request.saved,request.saved)
    }
    private fun operation(action: suspend () -> Unit) {
        busy = true
        notice = ""
        job = scope.launch {
            try { action() }
            catch (ex: CancellationException) { throw ex }
            catch (_: UnsatisfiedLinkError) {
                status = RdpStatus.FAILED
                notice = "Desktop engine missing. Rebuild for this device."
            } catch (_: Exception) {
                status = RdpStatus.FAILED
                notice = if (readFailed) "Could not read the saved desktop. Unlock this device and retry."
                    else "Could not use secure storage. Try unlocking again, or enter your password manually."
            } finally { busy = false }
        }
    }
    fun load() = operation {
        readFailed = true
        stored = withContext(storage) { vault.read(host) }
        profile = stored
        trackpad = stored.trackpad
        readFailed = false
        status = RdpStatus.SETUP
    }
    private suspend fun save(next: DesktopProfile) {
        if (disposed) return
        withContext(storage) { vault.write(host,next) }
        stored = next
        profile = next
    }
    fun confirmPin() {
        if (!busy && status == RdpStatus.CERTIFICATE && certificate.matches(Regex("[A-F0-9]{64}"))) {
            operation {
                val verified = profile.copy(pin=certificate,sealedPassword="")
                // Checking another endpoint must not destroy the working profile.
                if (stored.pin.isEmpty()) save(verified) else profile = verified
                manualCheck = false
                status = RdpStatus.SETUP
                notice = "Fingerprint pinned. Sign in with your workstation account."
            }
        }
    }
    fun forget() {
        if (!busy) operation {
            val changed = status == RdpStatus.CHANGED
            withContext(storage) { vault.remove(host) }
            clearPending()
            manualCheck = changed
            // Recheck the exact listener that failed, even if the agent has changed routes.
            profile = if (changed) DesktopProfile(destination,profile.port) else DesktopProfile.default(host)
            stored = profile
            certificate = ""
            trackpad = false
            readFailed = false
            status = RdpStatus.SETUP
            notice = if (changed) "Desktop settings removed. Check the certificate and verify all digits independently."
                else "Desktop settings, trust and saved password removed."
        }
    }
    fun forgetPassword() {
        if (!busy) operation {
            save(stored.copy(sealedPassword=""))
            withContext(storage) { vault.deletePasswordKey(host) }
            notice = "Saved password removed."
        }
    }

    fun start(next: DesktopProfile, password: ByteArray, remember: Boolean, saved: Boolean) {
        if (disposed || busy || readFailed || !next.validEndpoint) { password.fill(0); return }
        clearPending()
        cancel = false
        certificate = ""
        retryCount = 0
        error = 0
        status = RdpStatus.CONNECTING
        destination = next.route(host)
        operation {
            var secret = password
            try {
                val target = connection(next)
                trackpad = target.trackpad
                if (target.pin.isEmpty()) check(password.isEmpty() && !saved && !remember)
                else check(target.valid)
                check(!remember || (target.nla && !saved))
                if (saved) withContext(storage) { secret = vault.decrypt(host,target) }
                val encrypted = if (remember) withContext(storage) { vault.encrypt(host,target,secret) } else ""
                // Connection attempts are provisional, including an interrupted NLA exchange.
                profile = target
                var wasLive = false
                while (!cancel && !disposed) {
                    var result = RdpStatus.UNAVAILABLE
                    for (address in profile.routes(host)) {
                        if (cancel || disposed) break
                        destination = address
                        certificate = ""
                        result = attempt(address, secret, encrypted) { wasLive = true }
                        // A second path is safe only before TLS authentication.
                        // Never retry a declined login or a changed certificate.
                        if (result != RdpStatus.UNAVAILABLE || certificate.isNotEmpty()) break
                    }
                    if (cancel || disposed) break
                    val wait = retryDelay(result, profile.retry, retryCount, wasLive)
                    if (wait == null) {
                        status = result
                        break
                    }
                    status = RdpStatus.RECONNECTING
                    retryCount++
                    delay(wait)
                }
            } finally {
                secret.fill(0)
                password.fill(0)
            }
        }
    }

    private suspend fun attempt(address: String, password: ByteArray, encrypted: String, onLive: () -> Unit): RdpStatus = coroutineScope {
        val networkLimited = metered
        val (w,h) = profile.resolution.dimensions(layout.first,layout.second,networkLimited)
        val config = if (profile.followHost) profile.copy(lastRoute=address) else profile
        val handle = RdpNative.create(app.noBackupFilesDir.path)
        if (handle == 0L) return@coroutineScope RdpStatus.FAILED
        id = handle
        measurements = null
        sink?.let { RdpNative.surface(handle,it) }
        val worker = async(Dispatchers.IO) {
            val checkOnly = config.pin.isEmpty()
            RdpNative.run(handle,address,config.port,if (checkOnly) "" else config.account,
                if (checkOnly) "" else config.realm,password,config.pin,
                config.nla,w,h,networkLimited,config.video)
        }
        val deadline = SystemClock.elapsedRealtime() + 25_000
        var started = 0L
        var last = 0L
        var frames = 0L
        var bytes = 0L
        try {
            while (!worker.isCompleted && !cancel) {
                val sample = RdpNative.metrics(handle) ?: break
                val now = SystemClock.elapsedRealtime()
                if (started == 0L && now > deadline) {
                    RdpNative.stop(handle)
                    return@coroutineScope if (status == RdpStatus.AUTHENTICATING) RdpStatus.FAILED else RdpStatus.UNAVAILABLE
                }
                when (RdpStatus.entries[sample[0].toInt()]) {
                    RdpStatus.AUTHENTICATING -> status = RdpStatus.AUTHENTICATING
                    RdpStatus.LIVE -> {
                        remote = sample[1].toInt() to sample[2].toInt()
                        if (started == 0L) {
                            started = now
                            last = now
                            status = RdpStatus.LIVE
                            onLive()
                            val accepted = config.copy(trackpad=trackpad).afterLogin(encrypted,stored)
                            if (accepted != stored) {
                                try { save(accepted) }
                                catch (ex: CancellationException) { throw ex }
                                catch (_: Exception) {
                                    Toast.makeText(app,"Connected, but the new login could not be saved.",Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        if (now - last >= 1000L) {
                            // Give a later outage its own budget, but bound a flapping connection.
                            if (retryCount > 0 && now - started >= 30_000L) retryCount = 0
                            measurements = Measurements(((sample[3]-frames)*1000/(now-last)).toInt(),
                                (sample[4]-bytes)*1000/(now-last)/1024,(now-started)/1000,sample[5] != 0L,sample[7].toInt())
                            last = now; frames = sample[3]; bytes = sample[4]
                        }
                    }
                    else -> Unit
                }
                delay(if (started == 0L) 60 else if (sink != null) 120 else 500)
            }
            val result = RdpStatus.entries[worker.await()]
            error = RdpNative.metrics(handle)?.get(6)?.toInt() ?: 0
            certificate = RdpNative.fingerprint(handle)
            result
        } finally {
            blur()
            id = 0L
            RdpNative.stop(handle)
            withContext(NonCancellable) { worker.join() }
            RdpNative.destroy(handle)
        }
    }
}
