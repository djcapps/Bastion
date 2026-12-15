package com.bastion.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.bastion.app.rdp.DesktopMode
import androidx.compose.material3.CircularProgressIndicator
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.bastion.app.rdp.DesktopLayer
import com.bastion.app.rdp.DesktopSessions
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bastion.app.ui.theme.GlassAlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bastion.app.data.*
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.components.CommandHints
import com.bastion.app.ui.components.CommandLine
import com.bastion.app.ui.components.LocalConsoleInput
import com.bastion.app.ui.components.CopyLines
import java.io.File
import com.bastion.app.ui.screens.*
import com.bastion.app.ui.theme.BastionTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private class PairingEdit(val change: (PairedState) -> PairedState, val onSaved: () -> Unit)

private enum class ActiveScreen { DECK, TERMINAL, PAIR, HTTP_HARNESS }

class MainActivity : ComponentActivity() {
    private val desktops by viewModels<DesktopSessions>()
    // Keep physical key ownership until UP, even if the desktop is minimized
    // mid-keystroke. Never let the tail of a shortcut reach a different editor.
    private val remoteKeys = mutableMapOf<Pair<Int,Int>, Long>()

    private fun routeDesktopKey(event: KeyEvent): Boolean {
        val view = desktops.current?.view
        val key = event.deviceId to (event.scanCode.takeIf { it != 0 } ?: -event.keyCode)
        val fresh = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (fresh) remoteKeys.remove(key)
        else remoteKeys[key]?.let { since ->
            // During a chord Android can report the newest key's DOWN time on
            // an earlier modifier's UP. Only older events belong to a stale press.
            if (event.downTime >= since) {
                if (event.action == KeyEvent.ACTION_UP) remoteKeys.remove(key)
                view?.routeKey(event)
            }
            return true
        }
        if (view?.routeKey(event) != true) return false
        if (fresh) remoteKeys[key] = event.downTime
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val session = desktops.current
            // Include the keyboard strip so tapping a shortcut can borrow held keys.
            if (session?.view?.isFocused == true &&
                !session.frame.contains(androidx.compose.ui.geometry.Offset(event.x,event.y))) {
                session.blur()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onPause() {
        desktops.background()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        desktops.resume()
    }

    private val deepLinkPairUri = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val local = window.callback
        window.callback = object : android.view.Window.Callback by local {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                routeDesktopKey(event) || local.dispatchKeyEvent(event)
        }
        val systemBars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = systemBars, navigationBarStyle = systemBars)
        val store = BastionStore(applicationContext)
        deepLinkPairUri.value = intent?.dataString?.takeIf { it.startsWith("bastion://pair?") }

        setContent {
            BastionTheme {
                Box(Modifier.fillMaxSize()) {
                    val mode = desktops.current?.window?.mode
                    val underlay = if (mode == DesktopMode.FULL || mode == DesktopMode.MAX)
                        Modifier.clearAndSetSemantics { } else Modifier
                    Box(underlay) {
                        BastionAppRoot(
                            context = applicationContext,
                            store = store,
                            desktops = desktops,
                            deepLinkPairUri = deepLinkPairUri.value,
                            onConsumeDeepLink = {
                                deepLinkPairUri.value = null
                                setIntent(Intent(intent).setData(null))
                            }
                        )
                    }
                    DesktopLayer(desktops, this@MainActivity)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.dataString?.takeIf { it.startsWith("bastion://pair?") }?.let {
            deepLinkPairUri.value = it
        }
    }
}

@Composable
private fun BastionAppRoot(
    context: Context,
    store: BastionStore,
    desktops: DesktopSessions,
    deepLinkPairUri: String? = null,
    onConsumeDeepLink: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    var unlockAttempt by remember { mutableIntStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    var pairedState by remember { mutableStateOf<PairedState?>(null) }
    LaunchedEffect(store, unlockAttempt) {
        try {
            pairedState = withContext(Dispatchers.IO) { store.loadPairedState() }
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    if (loadFailed) {
        StorageRetryDialog("Bastion could not read the device identity and paired workstations.") {
            loadFailed = false
            unlockAttempt++
        }
    }
    val saved = pairedState ?: run {
        if (!loadFailed) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val clientSecretHex = saved.secret
    val appearance = remember { DeckAppearance(context) }

    var screen by remember { mutableStateOf(ActiveScreen.DECK) }
    var showSetupGuide by rememberSaveable {
        mutableStateOf(saved.hosts.isEmpty() && saved.pending == null && store.setupPending && deepLinkPairUri == null)
    }
    fun closeSetupGuide() {
        showSetupGuide = false
        store.finishSetupGuide()
    }
    var hosts by remember { mutableStateOf(saved.hosts) }
    // Disambiguate only in the UI. Keep the user's actual alias in the pairing record.
    val sessionHosts = remember(hosts) {
        hosts.map { h ->
            val label = h.displayLabel(hosts)
            if (label == h.label) h else h.copy(alias = label)
        }
    }
    fun openDesktop(host: SavedHost) {
        sessionHosts.firstOrNull { it.id == host.id }?.let(desktops::open)
    }
    var selectedHostId by remember {
        mutableStateOf(hosts.firstOrNull { it.id == appearance.lastHost }?.id ?: hosts.firstOrNull()?.id)
    }
    LaunchedEffect(selectedHostId) { appearance.lastHost = selectedHostId }
    var renderStyle by remember { mutableStateOf(store.getPreferredStyle()) }
    var magicPulse by remember { mutableStateOf(store.getMagicPulse()) }
    var termFontSp by remember { mutableFloatStateOf(store.getTermFontSp()) }
    var history by remember { mutableStateOf(store.loadHistory()) }

    // Android Back gesture/button returns cleanly to Deck instead of exiting the app
    BackHandler(enabled = screen != ActiveScreen.DECK || showSetupGuide) {
        if (showSetupGuide) closeSetupGuide() else screen = ActiveScreen.DECK
    }

    // Live connection & telemetry state keyed by SavedHost.id
    val connIds = remember { mutableStateMapOf<String, Long>() }
    val snapshots = remember { mutableStateMapOf<String, HostSnapshotData>() }
    val connectingIds = remember { mutableStateListOf<String>() }
    val hostErrors = remember { mutableStateMapOf<String, String>() }
    val reconnects = remember { mutableStateMapOf<String, ReconnectSchedule>() }

    // Multi-tab terminal state
    val notebook = remember { SessionTabs(context) }
    val tabs = remember {
        mutableStateListOf<TerminalTab>().apply {
            addAll(notebook.restore(sessionHosts))
            forEach { BastionNative.termRestore(it.termId) }
        }
    }
    var activeTermId by remember {
        mutableStateOf(tabs.find { it.termId == notebook.selected() }?.termId ?: tabs.lastOrNull()?.termId)
    }
    LaunchedEffect(tabs.toList(), activeTermId) { notebook.save(tabs, activeTermId) }
    LaunchedEffect(sessionHosts) {
        desktops.refresh(sessionHosts)
        for (index in tabs.indices) {
            val tab = tabs[index]
            val h = sessionHosts.firstOrNull { it.id == tab.hostId } ?: continue
            val title = h.label + ":" + tab.title.substringAfterLast(':')
            if (title != tab.title) tabs[index] = tab.copy(title = title)
        }
    }
    val memory = remember { TerminalMemory(File(context.noBackupFilesDir, "terminal-memory"), KeystoreSealer) }
    val pendingScreens = remember { mutableSetOf<Long>() }
    val memoryErrors = remember { mutableStateMapOf<Long, String>() }
    fun checkpoint(tid: Long, erase: Boolean = false) {
        val tab = tabs.find { it.termId == tid }
        if (!erase && (tab == null || tab.memoryDays == 0 || tab.closePending)) return
        scope.launch {
            val result = withContext(TerminalMemory.io + NonCancellable) {
                runCatching {
                    if (erase) memory.erase(tid)
                    else CopyLines.read(tid, 0, null)?.let { screen ->
                        memory.save(checkNotNull(tab), screen.lines, System.currentTimeMillis(), screen.first)
                    }
                }
            }
            if (result.isSuccess) memoryErrors.remove(tid)
            else {
                val error = if (erase) "Could not delete saved output" else "Could not save encrypted output"
                if (erase) android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_LONG).show()
                memoryErrors[tid] = error
            }
        }
    }
    fun flushScreens() {
        val dirty = pendingScreens.toList()
        pendingScreens.clear()
        dirty.forEach { checkpoint(it) }
    }
    LaunchedEffect(memory) {
        while (isActive) {
            val current = tabs.toList()
            withContext(TerminalMemory.io) { runCatching { memory.prune(current, System.currentTimeMillis()) } }
            delay(3_600_000)
        }
    }
    LaunchedEffect(memory, notebook) {
        while (isActive) {
            delay(2000)
            flushScreens()
        }
    }
    val epochs = remember { mutableMapOf<String, String>() }
    var renderTick by remember { mutableLongStateOf(0L) }
    var hints by remember { mutableStateOf<CommandHints?>(null) }
    var revision by remember { mutableLongStateOf(0L) }
    var predictFor by remember { mutableStateOf<Long?>(null) }
    val drafts = remember { mutableStateMapOf<Long, String>() }
    fun resetHints() {
        revision++
        hints = null
        predictFor = null
    }
    val consoles = remember { mutableMapOf<Long, LocalConsoleInput>() }

    var scanOnEntry by remember { mutableStateOf(false) }
    var pendingPair by remember { mutableStateOf(saved.pending) }
    var pairing by remember { mutableStateOf(PairingProgress(saved.pending)) }
    val pairBusy = pairing.stage != null
    fun openPairScreen(scan: Boolean = false) {
        scanOnEntry = scan
        pairing.error = null
        pairing.retryVisible = false
        screen = ActiveScreen.PAIR
    }

    // HTTP harness sheet state
    var activeHttpHost by remember { mutableStateOf<SavedHost?>(null) }
    var activeHttpHarness by remember { mutableStateOf<HarnessOption?>(null) }
    var activeHttpReqId by remember { mutableStateOf<String?>(null) }
    var httpOutput by remember { mutableStateOf("") }
    var httpStreaming by remember { mutableStateOf(false) }
    var httpError by remember { mutableStateOf<String?>(null) }

    val phoneMemSummary = remember { readPhoneMem(context) }
    val phoneStorageSummary = remember { readPhoneStorage() }

    fun syncLocalShellHosts() {
        val arr = JSONArray()
        hosts.forEach { h ->
            arr.put(JSONObject().apply {
                put("name", h.name)
                put("alias", h.alias)
                put("address", h.lastAddress)
                put("port", h.port)
                put("lan_ip", h.lanIp)
                put("tailscale_ip", h.tailscaleIp)
                put("macs", JSONArray(h.macs))
                put("os", h.os)
                put("online", snapshots.containsKey(h.id))
            })
        }
        BastionNative.localShellSyncHosts(arr.toString())
    }

    // Serialize edits off the UI thread. A failed edit stays at the head of the queue.
    val writes = remember { mutableStateListOf<PairingEdit>() }
    var writeFailed by remember { mutableStateOf(false) }
    fun changeHosts(change: (PairedState) -> PairedState, afterSave: () -> Unit = {}) {
        writes.add(PairingEdit(change, afterSave))
    }
    LaunchedEffect(writes.firstOrNull(), writeFailed) {
        if (writeFailed) return@LaunchedEffect
        val edit = writes.firstOrNull() ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { runCatching { store.update(edit.change) } }
        val next = result.getOrNull()
        if (next == null) {
            writeFailed = true
        } else {
            hosts = next.hosts
            pairing = pairing.afterCommit(pendingPair, next.pending)
            pendingPair = next.pending
            writes.removeAt(0)
            edit.onSaved()
            syncLocalShellHosts()
        }
    }
    if (writeFailed) {
        StorageRetryDialog("Bastion could not save your workstation. Unlock the phone or free up space, then retry.") {
            writeFailed = false
        }
    }

    // Write only stable inventory changes. Do not overwrite a newer alias or restore a removed host.
    val savingProfiles = remember { mutableSetOf<String>() }
    val routes = remember { mutableMapOf<String, String>() }
    fun recordSnapshot(hostId: String, json: JSONObject, saveProfile: Boolean = true) {
        val snapshot = HostSnapshotData.fromJson(json)
        val previous = snapshots.put(hostId, snapshot)
        if (!saveProfile || hostId in savingProfiles) return
        val current = hosts.find { it.id == hostId } ?: return
        val route = routes[hostId]
        val details = snapshot.updateSavedDetails(current, route)
        if (details == current) {
            if (previous == null) syncLocalShellHosts()
            return
        }
        savingProfiles.add(hostId)
        changeHosts({ state ->
            state.copy(hosts = state.hosts.map {
                if (it.id == hostId && it.certSha256 == current.certSha256) snapshot.updateSavedDetails(it, route) else it
            })
        }) { savingProfiles.remove(hostId) }
    }

    fun finishPair(attempt: Enrollment) {
        val host = attempt.host
        pairing.stage = "Saving workstation…"
        val paired = snapshots[host.id]?.updateSavedDetails(host, routes[host.id]) ?: host
        changeHosts({ it.confirm(attempt, paired) }) saved@{
            val installed = hosts.find { it.id == host.id && it.certSha256.equals(host.certSha256,true) }
            if (installed == null || pendingPair != null) {
                connIds.remove(host.id)?.let(BastionNative::agentDisconnect)
                return@saved
            }
            if (store.setupPending) closeSetupGuide()
            selectedHostId = installed.id
            if (screen == ActiveScreen.PAIR) screen = ActiveScreen.DECK
            Toast.makeText(context, installed.label + " saved on this phone", Toast.LENGTH_SHORT).show()
        }
    }

    fun dismissTab(tid: Long) {
        pendingScreens.remove(tid)
        checkpoint(tid, erase = true)
        BastionNative.termDestroy(tid)
        tabs.removeAll { it.termId == tid }
        consoles.remove(tid)?.close()
        drafts.remove(tid)
        if (activeTermId == tid) resetHints()
        if (activeTermId == tid) activeTermId = tabs.lastOrNull()?.termId
        if (tabs.isEmpty() && screen == ActiveScreen.TERMINAL) screen = ActiveScreen.DECK
    }

    fun restoreHostTabs(host: SavedHost, cid: Long, epoch: String) {
        tabs.toList().filter { it.hostId == host.id && it.state != SessionState.ENDED }.forEach { tab ->
            val problem = when {
                tab.epoch.isEmpty() || epoch.isEmpty() -> "This agent version cannot resume the earlier shell"
                tab.epoch != epoch -> "Agent restarted. The earlier shell has ended."
                else -> null
            }
            val idx = tabs.indexOfFirst { it.termId == tab.termId }
            if (problem != null && tab.closePending) {
                dismissTab(tab.termId)
            } else if (problem != null) {
                tabs[idx] = tab.copy(state = SessionState.ENDED, connId = -1, statusText = problem)
            } else {
                val sent = BastionNative.agentAttachShell(cid, tab.termId, tab.holdHours)
                tabs[idx] = tab.copy(connId = cid,
                    state = if (sent) SessionState.OPENING else SessionState.DETACHED,
                    statusText = if (sent) "Reattaching to host shell" else "Transport disconnected")
            }
        }
    }

    fun recordConnectionFailure(id: String, reason: String) {
        hostErrors[id] = reason
        reconnects[id] = (reconnects[id] ?: ReconnectSchedule())
            .afterFailure(reason, SystemClock.elapsedRealtime(), selected = id == selectedHostId)
    }

    fun connectAgentHost(host: SavedHost, pairToken: String? = null, attempt: Enrollment? = null, onDone: ((Boolean, String?) -> Unit)? = null) {
        if (connectingIds.contains(host.id)) {
            onDone?.invoke(false, "A connection to this workstation is in progress. Retry shortly.")
            return
        }
        connectingIds.add(host.id)
        val enrolling = attempt != null
        scope.launch {
            val spec = JSONObject().apply {
                put("endpoints", JSONArray(if (Build.VERSION.SDK_INT >= 31) host.agentAddresses() else host.endpoints()))
                put("port", host.port)
                put("cert_sha256", host.certSha256)
                put("client_secret_hex", clientSecretHex)
                put("device_name", Build.MODEL)
                if (!pairToken.isNullOrBlank()) put("pair_token", pairToken)
            }.toString()

            // JNI finishes even if the activity is destroyed. Take ownership of its result so
            // a late connection can be closed after disposal or removal of the saved host.
            val respRaw = withContext(NonCancellable) {
                withContext(Dispatchers.IO) { runCatching { BastionNative.agentConnect(spec) }.getOrNull() }
            }
            connectingIds.remove(host.id)
            val resp = respRaw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (!isActive || (if (enrolling) pendingPair != attempt else hosts.none { it.id == host.id && it.certSha256 == host.certSha256 })) {
                if (resp?.optBoolean("ok") == true) BastionNative.agentDisconnect(resp.getLong("conn_id"))
                return@launch
            }
            // A disconnect can reach the UI before the IO result. Check and adopt on the
            // same main-thread turn so a dead connection cannot suppress future retries.
            val authorized = resp?.optBoolean("ok", false) == true
            if (resp != null && authorized && BastionNative.agentIsConnected(resp.getLong("conn_id"))) {
                val cid = resp.getLong("conn_id")
                hostErrors.remove(host.id)
                reconnects.remove(host.id)
                connIds.put(host.id, cid)?.takeIf { it != cid }?.let { BastionNative.agentDisconnect(it) }
                val epoch = resp.optString("session_epoch")
                epochs[host.id] = epoch
                restoreHostTabs(host, cid, epoch)
                appearance.noteSeen(host.id)
                resp.optString("active_endpoint").asEndpoint()?.let { routes[host.id] = it }
                val snapObj = resp.optJSONObject("snapshot")
                if (snapObj != null) {
                    recordSnapshot(host.id, snapObj, saveProfile = !enrolling)
                }
                syncLocalShellHosts()
                onDone?.invoke(true, null)
            } else {
                // AuthOk consumed the invitation. Use the device key alone on recovery.
                if (authorized && enrolling) pairing.code = null
                val err = resp?.optString("error")?.takeIf { it.isNotBlank() } ?: "Connection lost"
                if (!enrolling) recordConnectionFailure(host.id, err)
                if (!enrolling && err.contains("Unrecognized client key")) {
                    tabs.indices.filter { tabs[it].hostId == host.id && tabs[it].state != SessionState.ENDED }.forEach {
                        tabs[it] = tabs[it].copy(state = SessionState.ENDED, connId = -1, statusText = "Device access revoked. Pair again.")
                    }
                }
                onDone?.invoke(false, err)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember(lifecycleOwner) { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    LaunchedEffect(Unit) { syncLocalShellHosts() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reconnects.filterValues { it.nextAttemptAt != null }.keys.forEach(reconnects::remove)
                if (pairing.retry.nextAttemptAt != null) pairing.retry = ReconnectSchedule()
                resumed = true
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                resumed = false
                flushScreens()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            connIds.values.toList().forEach { BastionNative.agentDisconnect(it) }
        }
    }

    if (resumed) ObserveRoutes(context) {
        if (pairing.retry.nextAttemptAt != null) pairing.retry = ReconnectSchedule()
        reconnects.filterValues { it.nextAttemptAt != null }.keys.forEach(reconnects::remove)
    }

    // Each saved host gets its next attempt after the previous one finishes. Removing a host,
    // backgrounding the activity, or starting an explicit attempt cancels its pending timer.
    if (resumed && screen != ActiveScreen.PAIR) {
        hosts.forEach { host ->
            key(host.id) {
                val schedule = reconnects[host.id] ?: ReconnectSchedule()
                if ((host.id != pendingPair?.host?.id || pairing.retry.nextAttemptAt == null) &&
                    host.id !in connIds && host.id !in connectingIds && schedule.nextAttemptAt != null) {
                    LaunchedEffect(schedule) {
                        delay(schedule.remainingMillis(SystemClock.elapsedRealtime()) ?: return@LaunchedEffect)
                        val current = hosts.find { it.id == host.id } ?: return@LaunchedEffect
                        if (schedule != (reconnects[current.id] ?: ReconnectSchedule())) return@LaunchedEffect
                        if (resumed && screen != ActiveScreen.PAIR && current.id !in connIds && current.id !in connectingIds) {
                            connectAgentHost(current)
                        }
                    }
                }
            }
        }
    }

    // A website or another app can send an intent. Parsing one never authorizes a connection.
    var incoming by remember { mutableStateOf<Pair<SavedHost,String>?>(null) }
    fun verifyPair(attempt: Enrollment, token: String?) {
        if (attempt != pendingPair || pairing.stage != null) return
        pairing.stage = if (token == null) "Restoring your connection…" else "Verifying workstation…"
        pairing.error = null
        pairing.retryVisible = false
        connectAgentHost(attempt.host, token, attempt) { ok, reason ->
            if (ok) finishPair(attempt)
            else pairing.failed(reason.orEmpty(), SystemClock.elapsedRealtime())
        }
    }

    fun pair(host: SavedHost, token: String) {
        if (pairing.stage != null) return
        val prior = pendingPair
        val next = Enrollment(host)
        pairing = PairingProgress(next).apply {
            stage = "Preparing secure storage…"
            code = token
        }
        changeHosts({ state ->
            if (state.pending == prior) state.copy(pending = next) else state
        }) {
            if (pendingPair == next) {
                pairing.stage = null
                verifyPair(next, token)
            } else if (pairing.attempt == next) {
                pairing = PairingProgress(pendingPair)
            }
        }
    }

    // The host may have consumed its one-use invitation just before a dropped reply.
    // Closing the UI or restarting keeps the staged route for proof with the device key.
    val recovering = pendingPair
    if (resumed && recovering != null && !pairBusy && incoming == null &&
        recovering.host.id !in connectingIds && (screen != ActiveScreen.PAIR || pairing.retryVisible)) {
        LaunchedEffect(recovering.id, pairing.retry) {
            delay(pairing.retry.remainingMillis(SystemClock.elapsedRealtime()) ?: return@LaunchedEffect)
            if (pendingPair == recovering && pairing.stage == null && resumed) verifyPair(recovering, pairing.code)
        }
    }

    fun closePairing() {
        pairing.code = null
        pairing.retryVisible = false
        screen = ActiveScreen.DECK
    }
    BackHandler(screen == ActiveScreen.PAIR) { closePairing() }

    fun readPair(uri: String): Pair<SavedHost,String>? {
        if (uri.length !in 1..8192 || !uri.startsWith("bastion://pair?")) return null
        return runCatching {
            val parsed = JSONObject(BastionNative.parsePairUri(uri))
            require(parsed.optBoolean("ok"))
            val payload = parsed.getJSONObject("payload")
            val host = savedHostFromPairPayload(payload).withExistingProfile(hosts)
            val token = payload.getString("pair_token")
            require(host.acceptsPairing(token))
            host to token
        }.getOrNull()
    }
    LaunchedEffect(deepLinkPairUri) {
        val uri = deepLinkPairUri ?: return@LaunchedEffect
        onConsumeDeepLink()
        if (!pairBusy && incoming == null) {
            incoming = readPair(uri)
            if (incoming == null) Toast.makeText(context,"Invalid Bastion pairing link.",Toast.LENGTH_LONG).show()
        }
    }
    incoming?.let { (host,token) ->
        val previous = pendingPair?.host?.takeUnless { it.certSha256.equals(host.certSha256, true) }
        GlassAlertDialog({ incoming=null },
            { Text(if (previous == null) "Pair this workstation?" else "Replace unfinished pairing?") },
            { Text((previous?.let { "This stops recovery for " + it.label + ". You may need its code again.\n\n" } ?: "") +
                host.name + "\n" + host.endpoints().joinToString("\n") { it + " · port " + host.port } + "\n\n" +
                "Only continue if you trust this computer. Bastion sends your phone model, public key and one-time code, then reconnects automatically.") },
            { TextButton(onClick={
                incoming=null
                showSetupGuide=false
                openPairScreen()
                pair(host,token)
            }) { Text("Pair") } },
            { TextButton(onClick={ incoming=null }) { Text("Cancel") } })
    }

    // Smooth batched event loop draining Rust JNI events (PTY output, snapshots, HTTP stream)
    LaunchedEffect(Unit) {
        while (isActive) {
            val raw = BastionNative.drainEvents()
            if (raw != "[]" && raw.length > 2) {
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                var dirty = false
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val ev = arr.optJSONObject(i) ?: continue
                        when (ev.optString("type")) {
                            "pty_dirty" -> {
                                dirty = true
                                ev.optString("session_id").toLongOrNull()?.let { pendingScreens.add(it) }
                            }
                            "snapshot" -> {
                                val cid = ev.optLong("conn_id")
                                val hid = connIds.entries.find { it.value == cid }?.key
                                val sObj = ev.optJSONObject("snapshot")
                                if (hid != null && sObj != null) {
                                    appearance.noteSeen(hid)
                                    recordSnapshot(hid, sObj)
                                }
                            }
                            "disconnected" -> {
                                val cid = ev.optLong("conn_id")
                                val hid = connIds.entries.find { it.value == cid }?.key
                                if (hid != null) {
                                    tabs.indices.filter { tabs[it].connId == cid && tabs[it].state != SessionState.ENDED }.forEach {
                                        val tab = tabs[it]
                                        val revoked = ev.optString("reason").contains("revoked", ignoreCase = true)
                                        val unsupported = tab.epoch.isEmpty()
                                        tabs[it] = tab.copy(connId = -1,
                                            state = if (revoked || unsupported) SessionState.ENDED else SessionState.DETACHED,
                                            statusText = when {
                                                revoked -> "Device access revoked. Pair again."
                                                unsupported -> "This agent version cannot resume the earlier shell"
                                                tab.closePending -> "Close pending reconnection"
                                                else -> "Disconnected. Waiting to reattach"
                                            })
                                    }
                                    connIds.remove(hid)
                                    snapshots.remove(hid)
                                    recordConnectionFailure(hid, ev.optString("reason", "Disconnected"))
                                    syncLocalShellHosts()
                                }
                            }
                            "shell_opened", "shell_unavailable", "shell_closed" -> {
                                val sid = ev.optString("session_id").toLongOrNull() ?: continue
                                val idx = tabs.indexOfFirst { it.termId == sid && it.connId == ev.optLong("conn_id") }
                                if (idx < 0) continue
                                val tab = tabs[idx]
                                when (ev.optString("type")) {
                                    "shell_opened" -> {
                                        if (tab.closePending) {
                                            BastionNative.agentCloseShell(tab.connId, sid)
                                        } else {
                                            tabs[idx] = tab.copy(state = SessionState.ATTACHED, statusText = "",
                                                confirmedHours = ev.optInt("retention_hours", -1).takeIf { it in HOLD_HOURS },
                                                cwd = ev.optString("cwd", tab.cwd))
                                        }
                                    }
                                    else -> {
                                        if (tab.closePending) {
                                            dismissTab(sid)
                                        } else {
                                            val message = when {
                                                !ev.isNull("message") -> ev.getString("message")
                                                !ev.isNull("exit_code") -> "Process exited (code " + ev.getInt("exit_code") + ")"
                                                else -> "Shell closed"
                                            }
                                            tabs[idx] = tab.copy(state = SessionState.ENDED, statusText = message)
                                            flushScreens()
                                            dirty = true
                                        }
                                    }
                                }
                            }
                            "http_prompt_chunk" -> {
                                val rid = ev.optString("request_id")
                                if (rid == activeHttpReqId) {
                                    val err = ev.optString("error").takeIf { it.isNotBlank() && it != "null" }
                                    if (err != null) {
                                        httpError = err
                                        httpStreaming = false
                                    } else {
                                        httpOutput += ev.optString("delta", "")
                                        if (ev.optBoolean("done", false)) {
                                            httpStreaming = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (dirty) renderTick++
            }
            val covered = desktops.current?.window?.mode.let { it == DesktopMode.MAX || it == DesktopMode.FULL }
            delay(when {
                !resumed -> 500L
                screen == ActiveScreen.TERMINAL && !covered -> 16L
                else -> 120L
            })
        }
    }

    fun openLocalShellTab() {
        val tid = BastionNative.termCreate(96, 36)
        consoles[tid] = LocalConsoleInput()
        val banner = "\u001B[1;38;2;242;241;248mBASTION\u001B[0m \u001B[38;2;154;159;165m· Android diagnostics (type 'help')\u001B[0m\r\n" +
            LocalConsoleInput.PROMPT
        BastionNative.termFeed(tid, banner.toByteArray())
        val tab = TerminalTab(termId = tid, title = "Phone console", kind = SessionKind.LOCAL)
        tabs.add(tab)
        activeTermId = tid
        resetHints()
        renderTick++
        screen = ActiveScreen.TERMINAL
    }

    fun openHostShellTab(host: SavedHost, shellId: String, command: String?, isHarness: Boolean, picker: String? = null) {
        val cid = connIds[host.id]
        if (cid == null) {
            connectAgentHost(host) { ok, _ ->
                if (ok) openHostShellTab(host, shellId, command, isHarness, picker)
            }
            return
        }
        val tid = BastionNative.termCreate(96, 36)
        val snap = snapshots[host.id]
        val cwd = snap?.defaultCwd ?: ""
        val label = picker ?: command ?: shellId
        val tab = TerminalTab(
            termId = tid,
            title = "${host.displayLabel(hosts)}:$label",
            kind = SessionKind.AGENT,
            hostId = host.id,
            connId = cid,
            shellId = shellId,
            cwd = cwd,
            isHarness = isHarness,
            picker = picker,
            state = SessionState.OPENING,
            statusText = "Opening host shell",
            epoch = epochs[host.id].orEmpty()
        )
        tabs.add(tab)
        activeTermId = tid
        resetHints()
        renderTick++
        screen = ActiveScreen.TERMINAL
        notebook.save(tabs, activeTermId)
        if (!BastionNative.agentOpenShell(cid, tid, shellId, cwd, command ?: "", 96, 36, tab.holdHours)) {
            tabs[tabs.indexOf(tab)] = tab.copy(state = SessionState.DETACHED, statusText = "Transport disconnected")
        }
    }

    fun showTerminalDeck() {
        val current = tabs.find { it.termId == activeTermId }
        hosts.find { it.id == current?.hostId }?.let { selectedHostId = it.id }
        screen = ActiveScreen.DECK
    }

    fun openSimilarTab() {
        val current = tabs.find { it.termId == activeTermId }
        val host = hosts.find { it.id == current?.hostId }
        when {
            current?.kind == SessionKind.LOCAL -> openLocalShellTab()
            current != null && host != null &&
                current.canOpenShell(host.id, connIds[host.id], snapshots[host.id]?.shells) -> {
                // Never repeat the command, picker or AI tool in the original tab.
                openHostShellTab(host, current.shellId, command = null, isHarness = false)
            }
            else -> showTerminalDeck()
        }
    }

    fun retryHost(tab: TerminalTab) {
        val host = hosts.find { it.id == tab.hostId } ?: return
        if (host.id in connectingIds) return
        // Establish the replacement before retiring the old connection. Never resend keystrokes.
        connectAgentHost(host) { ok, error ->
            if (!ok) android.widget.Toast.makeText(context, error ?: "Could not reconnect", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun sendBytesToTab(tab: TerminalTab, bytes: ByteArray): Boolean {
        if (tab.termId != activeTermId || tab.state != SessionState.ATTACHED || tab.closePending) return false
        resetHints()
        if (!tab.isHarness && bytes.isNotEmpty() &&
            (bytes.all { it.toInt() in 32..126 } || (bytes.size == 1 && bytes[0].toInt() == 127))) {
            predictFor = tab.termId
        }
        when (tab.kind) {
            SessionKind.AGENT -> {
                val current = tabs.find { it.termId == tab.termId }
                if (current == null || current.connId != tab.connId || current.state != SessionState.ATTACHED || current.closePending) return false
                if (BastionNative.agentSendInput(current.connId, current.termId, bytes)) return true
                tabs[tabs.indexOf(current)] = current.copy(state = SessionState.DETACHED, statusText = "Input not sent. Reconnecting")
                retryHost(current)
                return false
            }
            SessionKind.LOCAL -> {
                val console = consoles[tab.termId] ?: return false
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    console.send(bytes.toString(Charsets.UTF_8), history, echo = {
                        BastionNative.termFeed(tab.termId, it.toByteArray())
                        renderTick++
                    }) { command ->
                        history = store.pushHistory(command)
                        withContext(Dispatchers.IO) { BastionNative.localShellExec(tab.termId, command) }
                        renderTick++
                    }
                }
                return true
            }
        }
    }

    val activeTab = tabs.find { it.termId == activeTermId }
    val localConsole = activeTab?.kind == SessionKind.LOCAL
    var macros by remember(localConsole) { mutableStateOf(store.loadMacros(localConsole)) }
    fun currentLine(tab: TerminalTab): CommandLine? {
        if (screen != ActiveScreen.TERMINAL || activeTermId != tab.termId ||
            tab.state != SessionState.ATTACHED || tab.closePending ||
            tabs.none { it == tab }) return null
        val text = if (tab.kind == SessionKind.LOCAL) consoles[tab.termId]?.line
            else CommandHints.afterPrompt(BastionNative.termCurrentLine(tab.termId))
        return text?.let { CommandLine(tab, it, revision) }
    }

    LaunchedEffect(activeTab, screen) { resetHints() }
    // Wait for the shell to echo the edit. Subsequent output rechecks the visible prefix.
    LaunchedEffect(predictFor, revision, if (predictFor != null) renderTick else 0L) {
        val tab = activeTab?.takeIf { it.termId == predictFor } ?: return@LaunchedEffect
        delay(if (tab.kind == SessionKind.LOCAL) 60L else 120L)
        val line = currentLine(tab)
        hints = when {
            line == null || line.text.isBlank() -> null
            tab.kind == SessionKind.LOCAL ->
                CommandHints.fromJson(line, BastionNative.localShellComplete(line.text), automatic = true)
            else -> CommandHints.remote(line)
        }
    }

    fun requestTabCompletion(tab: TerminalTab) {
        resetHints()
        val line = currentLine(tab)
        if (tab.kind == SessionKind.LOCAL) {
            if (line != null) hints = CommandHints.fromJson(line, BastionNative.localShellComplete(line.text))
            return
        }
        // Different hosts use different offset units for Unicode. Defer to the actual shell.
        if (line == null || tab.isHarness || line.text.isBlank() || line.text.any { it.code > 127 }) {
            sendBytesToTab(tab, byteArrayOf(9))
            return
        }
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                BastionNative.agentComplete(tab.connId, tab.shellId, line.text, line.text.length, tab.cwd)
            }
            // A late reply must never edit another line or send a stray fallback Tab.
            if (currentLine(tab) != line) return@launch
            hints = CommandHints.fromJson(line, raw)
            if (hints == null) sendBytesToTab(tab, byteArrayOf(9))
        }
    }

    fun applySuggestion(tab: TerminalTab, item: CompletionSuggestion) {
        val payload = currentLine(tab)?.let { hints?.accept(it, item) }
        resetHints()
        if (payload != null && payload.isNotEmpty()) sendBytesToTab(tab, payload)
    }

    val hostTabs = tabs.filter { it.hostId == selectedHostId && it.kind == SessionKind.AGENT && it.state != SessionState.ENDED && !it.closePending }
    val resumeTab = hostTabs.find { it.termId == activeTermId } ?: hostTabs.lastOrNull()
    when (screen) {
        ActiveScreen.DECK -> if (showSetupGuide) SetupGuideScreen(
            firstLaunch = store.setupPending,
            onClose = ::closeSetupGuide,
            onPair = {
                closeSetupGuide()
                openPairScreen(it)
            }
        ) else DeckScreen(
            hosts = hosts,
            selectedHostId = selectedHostId,
            pending = pendingPair?.host,
            pendingStatus = pairing.stage ?: if (pairing.retry.nextAttemptAt != null)
                "Checking again automatically when your computer is reachable." else pairing.error,
            onResumePair = {
                if (pendingPair != null) {
                    scanOnEntry = false
                    pairing.retryVisible = true
                    screen = ActiveScreen.PAIR
                }
            },
            onDiscardPair = if (pairBusy) null else pendingPair?.let { attempt ->
                {
                    if (pendingPair == attempt && pairing.stage == null) {
                        pairing.stage = "Discarding unfinished pairing…"
                        changeHosts({ it.discard(attempt) })
                    }
                }
            },
            snapshots = snapshots,
            connectedIds = connIds.keys.toSet(),
            connectingHostIds = connectingIds.toSet(),
            hostErrors = hostErrors,
            appearance = appearance,
            renderStyle = renderStyle,
            animate = magicPulse,
            resumeAvailable = resumeTab != null,
            activeTabCount = tabs.size,
            phoneMemSummary = phoneMemSummary,
            phoneStorageSummary = phoneStorageSummary,
            onSelectHost = { id ->
                selectedHostId = id
                if (reconnects[id]?.nextAttemptAt != null) reconnects.remove(id)
            },
            onDesktop = ::openDesktop,
            onToggleStyle = {
                renderStyle = if (renderStyle == RenderStyle.BRAILLE) RenderStyle.HYBRID else RenderStyle.BRAILLE
                store.setPreferredStyle(renderStyle)
            },
            onToggleMotion = {
                magicPulse = !magicPulse
                store.setMagicPulse(magicPulse)
            },
            onOpenPair = { openPairScreen() },
            onOpenSetupGuide = { showSetupGuide = true },
            onResume = {
                resumeTab?.let { tab ->
                    activeTermId = tab.termId
                    screen = ActiveScreen.TERMINAL
                    tab.hostId?.let { id ->
                        if (reconnects[id]?.nextAttemptAt != null) reconnects.remove(id)
                    }
                }
            },
            onOpenTerminalTab = { screen = ActiveScreen.TERMINAL },
            onLaunchLocalShell = { openLocalShellTab() },
            onConnectHost = { connectAgentHost(it) },
            onLaunchHostShell = { h, sid, cmd, isHar -> openHostShellTab(h, sid, cmd, isHar) },
            onLaunchHttpHarness = launch@{ h, har ->
                if (!BuildConfig.ENABLE_HTTP_HARNESS) return@launch
                activeHttpHost = h
                activeHttpHarness = har
                httpOutput = ""
                httpError = null
                httpStreaming = false
                screen = ActiveScreen.HTTP_HARNESS
            },
            onWakeHost = { h ->
                scope.launch {
                    val sent = withContext(Dispatchers.IO) {
                        h.macs.map { runCatching { JSONObject(BastionNative.sendWol(it)).optBoolean("ok") }.getOrDefault(false) }.any { it }
                    }
                    if (sent && reconnects[h.id]?.nextAttemptAt != null) reconnects.remove(h.id)
                    val message = if (sent) "Wake packet sent to " + h.displayLabel(hosts) else "Could not send wake packet."
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onEditHost = { h, alias, address ->
                changeHosts({ state -> state.copy(hosts = state.hosts.map {
                    if (it.id == h.id) it.copy(alias = alias) else it
                }) }) {
                    if (address != null && h.id !in connIds) scope.launch {
                        // A timed retry may already be running while the address editor is open.
                        snapshotFlow { h.id !in connectingIds }.first { it }
                        if (h.id in connIds) return@launch
                        val current = hosts.find { it.id == h.id && it.certSha256 == h.certSha256 } ?: return@launch
                        connectAgentHost(current.copy(lastAddress = address))
                    }
                }
            },
            onDeleteHost = { h ->
                changeHosts({ state -> state.withoutHost(h.id) }) {
                    routes.remove(h.id)
                    appearance.forget(h.id)
                    desktops.remove(h)
                    tabs.filter { it.hostId == h.id }.forEach { tab ->
                        if (tab.connId > 0) BastionNative.agentCloseShell(tab.connId, tab.termId)
                        dismissTab(tab.termId)
                    }
                    connIds.remove(h.id)?.let { cid -> BastionNative.agentDisconnect(cid) }
                    snapshots.remove(h.id)
                    hostErrors.remove(h.id)
                    reconnects.remove(h.id)
                    if (selectedHostId == h.id) selectedHostId = hosts.firstOrNull()?.id
                }
            }
        )

        ActiveScreen.TERMINAL -> TerminalScreen(
            desktopVisible = desktops.current != null,
            tabs = tabs,
            onDesktop = ::openDesktop,
            hosts = sessionHosts,
            appearance = appearance,
            onCustomizeTab = { tab, name, color ->
                val i = tabs.indexOfFirst { it.termId == tab.termId }
                if (i >= 0) tabs[i] = tabs[i].copy(nickname = name, marker = color)
            },
            memory = memory,
            memoryErrors = memoryErrors,
            connecting = connectingIds.toSet(),
            onRetry = ::retryHost,
            onRecover = { tab, action ->
                val host = hosts.find { it.id == tab.hostId }
                val snapshot = snapshots[tab.hostId]
                if (host != null && snapshot != null && action.available(snapshot) && host.id in connIds) {
                    val shell = snapshot.shells.find { it.id == tab.shellId } ?: snapshot.shells.first()
                    openHostShellTab(host, shell.id, action.command, action.tool != null, action.tool?.let { action.label })
                } else android.widget.Toast.makeText(context, "Reconnect to this workstation first", android.widget.Toast.LENGTH_SHORT).show()
            },
            onRetention = { tab, hours ->
                val index = tabs.indexOf(tab)
                if (index >= 0 && hours in HOLD_HOURS && tab.state == SessionState.ATTACHED && !tab.closePending) {
                    if (BastionNative.agentAttachShell(tab.connId, tab.termId, hours)) {
                        tabs[index] = tab.copy(holdHours = hours, state = SessionState.OPENING, statusText = "Updating session")
                    } else retryHost(tab)
                }
            },
            onMemory = { tab, days ->
                val index = tabs.indexOf(tab)
                if (index >= 0 && days in MEMORY_DAYS) {
                    tabs[index] = tab.copy(memoryDays = days)
                    notebook.save(tabs, activeTermId)
                    checkpoint(tab.termId, erase = days == 0)
                }
            },
            snapshots = snapshots,
            activeTermId = activeTermId,
            renderTick = renderTick,
            fontSp = termFontSp,
            suggestions = hints?.takeIf { it.origin.tab == activeTab }?.items.orEmpty(),
            drafts = drafts,
            macros = macros,
            history = if (localConsole) history else emptyList(),
            onSelectTab = {
                activeTermId = it
                resetHints()
            },
            onCloseTab = { tid ->
                val idx = tabs.indexOfFirst { it.termId == tid }
                if (idx >= 0) {
                    val tab = tabs[idx]
                    if (tab.kind == SessionKind.LOCAL || tab.state == SessionState.ENDED || tab.epoch.isEmpty()) {
                        if (tab.kind == SessionKind.AGENT && tab.connId > 0) BastionNative.agentCloseShell(tab.connId, tid)
                        dismissTab(tid)
                    } else {
                        tabs[idx] = tab.copy(closePending = true, state = SessionState.DETACHED,
                            statusText = if (tab.connId > 0) "Closing shell" else "Close pending reconnection")
                        if (tab.connId > 0) BastionNative.agentCloseShell(tab.connId, tid)
                    }
                }
            },
            onNewLocalTab = { openLocalShellTab() },
            onNewTab = ::openSimilarTab,
            onBackToDeck = ::showTerminalDeck,
            onFontSpChange = { sp ->
                termFontSp = sp
                store.setTermFontSp(sp)
            },
            onGridResized = { tab, cols, rows ->
                when (tab.kind) {
                    SessionKind.LOCAL -> {
                        consoles[tab.termId]?.columns = cols
                        BastionNative.termResize(tab.termId, cols, rows)
                    }
                    SessionKind.AGENT -> BastionNative.agentResizePty(tab.connId, tab.termId, cols, rows)
                }
                renderTick++
            },
            onSendBytes = { tab, bytes -> sendBytesToTab(tab, bytes) },
            onRequestComplete = { tab -> requestTabCompletion(tab) },
            onApplySuggestion = { tab, item -> applySuggestion(tab, item) },
            onRunMacro = { tab, macro ->
                if (!sendBytesToTab(tab, (macro.command + "\r").toByteArray(Charsets.UTF_8))) {
                    android.widget.Toast.makeText(context, "Command was not sent. Check the session.", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onAddMacro = { name, cmd ->
                val updated = macros.filterNot { it.name.equals(name, ignoreCase = true) } + ScriptMacro(name, cmd)
                macros = updated
                store.saveMacros(updated, localConsole)
            },
            onDeleteMacro = { macro ->
                val updated = macros.filterNot { it.name == macro.name && it.command == macro.command }
                macros = updated
                store.saveMacros(updated, localConsole)
            },
            onRunHistory = { tab, cmd ->
                sendBytesToTab(tab, cmd.toByteArray(Charsets.UTF_8))
            }
        )

        ActiveScreen.PAIR -> if (incoming == null) PairScreen(
            stage = pairing.stage,
            offerVpn = pairing.offerVpn,
            startScan = scanOnEntry,
            onNewCode = { pairing.retryVisible = false; pairing.error = null; pairing.code = null },
            errorMsg = pairing.error,
            onRetry = pendingPair?.takeIf { pairing.retryVisible }?.let { attempt -> { verifyPair(attempt, pairing.code) } },
            onPairUri = { uri ->
                val request = readPair(uri)
                if (request == null) {
                    pairing.retryVisible = false
                    pairing.code = null
                    pairing.error = "Invalid pairing link. Scan a fresh code from your computer."
                } else if (pendingPair?.host?.certSha256?.equals(request.first.certSha256, true) == false) {
                    incoming = request
                } else pair(request.first,request.second)
            },
            onClose = ::closePairing
        )

        ActiveScreen.HTTP_HARNESS -> {
            val h = activeHttpHost
            val har = if (BuildConfig.ENABLE_HTTP_HARNESS) activeHttpHarness else null
            if (h != null && har != null) {
                HttpHarnessSheet(
                    host = h,
                    harness = har,
                    outputText = httpOutput,
                    streaming = httpStreaming,
                    errorMsg = httpError,
                    onSendPrompt = { model, prompt ->
                        val cid = connIds[h.id] ?: return@HttpHarnessSheet
                        val rid = UUID.randomUUID().toString()
                        activeHttpReqId = rid
                        httpOutput = ""
                        httpError = null
                        httpStreaming = true
                        BastionNative.agentHttpPrompt(cid, rid, har.id, model, prompt)
                    },
                    onClose = { screen = ActiveScreen.DECK }
                )
            } else {
                screen = ActiveScreen.DECK
            }
        }


    }
}

@Composable
private fun StorageRetryDialog(message: String, onRetry: () -> Unit) {
    GlassAlertDialog(
        onDismissRequest = {},
        title = { Text("Secure storage unavailable") },
        text = { Text("$message Unlock your device and retry.") },
        confirmButton = { TextButton(onClick = onRetry) { Text("Retry") } }
    )
}

private fun savedHostFromPairPayload(p: JSONObject): SavedHost {
    fun listOf(key: String): List<String> {
        val arr = p.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() && s != "null" } }
    }
    return SavedHost(
        // Concurrent scans of a new workstation must refer to the same local profile.
        id = UUID.nameUUIDFromBytes(p.getString("cert_sha256").lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)).toString(),
        name = p.getString("host_name"),
        lanIp = p.optString("lan_ip").takeIf { it.isNotBlank() && it != "null" },
        tailscaleIp = p.optString("tailscale_ip").takeIf { it.isNotBlank() && it != "null" },
        port = p.optInt("port", 9842),
        rdpPort = p.optInt("rdp_port").takeIf { it in 1..65535 },
        certSha256 = p.getString("cert_sha256"),
        macs = listOf("macs"),
        os = p.optString("os", "unknown"),
        cpuSummary = p.optString("cpu_summary").takeIf { it.isNotBlank() && it != "null" },
        ramGb = if (p.has("ram_gb") && !p.isNull("ram_gb")) p.optInt("ram_gb").takeIf { it > 0 } else null,
        knownGpus = listOf("gpus"),
        knownShells = listOf("shells"),
        knownHarnesses = listOf("harnesses"),
        knownRuntimes = listOf("runtimes")
    )
}

private fun readPhoneMem(context: Context): String {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    val totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
    val usedGb = (mi.totalMem - mi.availMem) / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f / %.1f GiB", usedGb, totalGb)
}

private fun readPhoneStorage(): String {
    val stat = StatFs(Environment.getDataDirectory().path)
    val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
    val usedGb = (stat.totalBytes - stat.availableBytes) / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.0f / %.0f GiB", usedGb, totalGb)
}
