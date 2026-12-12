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
import androidx.activity.ComponentActivity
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
import com.bastion.app.ui.components.CopyLines
import java.io.File
import com.bastion.app.ui.screens.*
import com.bastion.app.ui.theme.BastionTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private enum class ActiveScreen { DECK, TERMINAL, PAIR, HTTP_HARNESS }

class MainActivity : ComponentActivity() {
    private val deepLinkPairUri = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val systemBars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = systemBars, navigationBarStyle = systemBars)
        val store = BastionStore(applicationContext)
        deepLinkPairUri.value = intent?.dataString?.takeIf { it.startsWith("bastion://pair?") }

        setContent {
            BastionTheme {
                BastionAppRoot(
                    context = applicationContext,
                    store = store,
                    deepLinkPairUri = deepLinkPairUri.value,
                    onConsumeDeepLink = {
                        deepLinkPairUri.value = null
                        setIntent(Intent(intent).setData(null))
                    }
                )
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
    val saved = pairedState ?: return
    val clientSecretHex = saved.secret
    val appearance = remember { DeckAppearance(context) }

    var screen by remember { mutableStateOf(ActiveScreen.DECK) }
    var showSetupGuide by rememberSaveable {
        mutableStateOf(saved.hosts.isEmpty() && store.setupPending && deepLinkPairUri == null)
    }
    fun closeSetupGuide() {
        showSetupGuide = false
        store.finishSetupGuide()
    }
    var hosts by remember { mutableStateOf(saved.hosts) }
    var selectedHostId by remember {
        mutableStateOf(hosts.firstOrNull { it.id == appearance.lastHost }?.id ?: hosts.firstOrNull()?.id)
    }
    LaunchedEffect(selectedHostId) { appearance.lastHost = selectedHostId }
    var renderStyle by remember { mutableStateOf(store.getPreferredStyle()) }
    var magicPulse by remember { mutableStateOf(store.getMagicPulse()) }
    var termFontSp by remember { mutableFloatStateOf(store.getTermFontSp()) }
    var macros by remember { mutableStateOf(store.loadMacros()) }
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
            addAll(notebook.restore(hosts))
            forEach { BastionNative.termRestore(it.termId) }
        }
    }
    var activeTermId by remember {
        mutableStateOf(tabs.find { it.termId == notebook.selected() }?.termId ?: tabs.lastOrNull()?.termId)
    }
    LaunchedEffect(tabs.toList(), activeTermId) { notebook.save(tabs, activeTermId) }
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
    val localLineBuffers = remember { mutableMapOf<Long, StringBuilder>() }

    // Pair screen state
    var pairBusy by remember { mutableStateOf(false) }
    var pairError by remember { mutableStateOf<String?>(null) }
    fun openPairScreen() {
        pairError = null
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
                put("lan_ip", h.lanIp ?: "")
                put("tailscale_ip", h.tailscaleIp ?: "")
                put("macs", JSONArray(h.macs))
                put("os", h.os)
                put("online", snapshots.containsKey(h.id))
            })
        }
        BastionNative.localShellSyncHosts(arr.toString())
    }

    // Retain the operation in memory so a consumed QR token is never required to retry a write.
    val pendingHostWrites = remember { mutableStateListOf<() -> Boolean>() }
    fun changeHosts(transform: (List<SavedHost>) -> List<SavedHost>, afterSave: () -> Unit) {
        val write = {
            val next = try {
                store.updateHosts(transform)
            } catch (_: Exception) {
                null
            }
            if (next != null) {
                hosts = next
                afterSave()
                syncLocalShellHosts()
            }
            next != null
        }
        if (pendingHostWrites.isNotEmpty() || !write()) pendingHostWrites.add(write)
    }
    if (pendingHostWrites.isNotEmpty()) {
        StorageRetryDialog("Bastion could not save your change to paired workstations.") {
            while (pendingHostWrites.isNotEmpty() && pendingHostWrites.first().invoke()) {
                pendingHostWrites.removeAt(0)
            }
        }
    }

    // Coalesce telemetry changes while the encrypted host store is waiting for a retry.
    val pendingProfiles = remember { mutableMapOf<String, SavedHost>() }
    fun recordSnapshot(hostId: String, json: JSONObject, saveProfile: Boolean = true) {
        val snapshot = HostSnapshotData.fromJson(json)
        snapshots[hostId] = snapshot
        if (!saveProfile) return
        val current = hosts.find { it.id == hostId } ?: return
        val next = snapshot.updateSavedDetails(pendingProfiles[hostId] ?: current)
        if (hostId !in pendingProfiles && next == current) return
        if (pendingProfiles.put(hostId, next) != null) return
        changeHosts({ entries ->
            val details = pendingProfiles.getValue(hostId)
            entries.map { if (it.id == hostId) it.copy(reportedOs = details.reportedOs, clusterName = details.clusterName) else it }
        }) { pendingProfiles.remove(hostId) }
    }

    fun finishPair(host: SavedHost) {
        val paired = snapshots[host.id]?.updateSavedDetails(host) ?: host
        changeHosts({ entries -> entries.withPairing(paired) }) {
            if (store.setupPending) closeSetupGuide()
            selectedHostId = paired.withExistingProfile(hosts).id
            screen = ActiveScreen.DECK
        }
    }

    fun hostFromUri(payload: JSONObject): SavedHost {
        return savedHostFromPairPayload(payload).withExistingProfile(hosts)
    }

    fun dismissTab(tid: Long) {
        pendingScreens.remove(tid)
        checkpoint(tid, erase = true)
        BastionNative.termDestroy(tid)
        tabs.removeAll { it.termId == tid }
        localLineBuffers.remove(tid)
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
        reconnects[id] = (reconnects[id] ?: ReconnectSchedule()).afterFailure(reason, SystemClock.elapsedRealtime())
    }

    fun connectAgentHost(host: SavedHost, pairToken: String? = null, onDone: ((Boolean, String?) -> Unit)? = null) {
        if (connectingIds.contains(host.id)) {
            onDone?.invoke(false, "A connection to this workstation is in progress. Retry shortly.")
            return
        }
        connectingIds.add(host.id)
        scope.launch {
            val spec = JSONObject().apply {
                put("endpoints", JSONArray(host.endpoints()))
                put("port", host.port)
                put("cert_sha256", host.certSha256)
                put("client_secret_hex", clientSecretHex)
                put("device_name", Build.MODEL)
                if (!pairToken.isNullOrBlank()) put("pair_token", pairToken)
            }.toString()

            // JNI finishes even if the activity is destroyed. Take ownership of its result so
            // a late connection can be closed after disposal or removal of the saved host.
            val respRaw = withContext(NonCancellable) {
                withContext(Dispatchers.IO) { BastionNative.agentConnect(spec) }
            }
            connectingIds.remove(host.id)
            val resp = runCatching { JSONObject(respRaw) }.getOrNull()
            if (!isActive || (pairToken == null && hosts.none { it.id == host.id })) {
                if (resp?.optBoolean("ok") == true) BastionNative.agentDisconnect(resp.getLong("conn_id"))
                return@launch
            }
            if (resp != null && resp.optBoolean("ok", false)) {
                hostErrors.remove(host.id)
                reconnects.remove(host.id)
                val cid = resp.getLong("conn_id")
                connIds.put(host.id, cid)?.takeIf { it != cid }?.let { BastionNative.agentDisconnect(it) }
                val epoch = resp.optString("session_epoch")
                epochs[host.id] = epoch
                restoreHostTabs(host, cid, epoch)
                appearance.noteSeen(host.id)
                val snapObj = resp.optJSONObject("snapshot")
                if (snapObj != null) {
                    recordSnapshot(host.id, snapObj, saveProfile = pairToken == null)
                }
                syncLocalShellHosts()
                onDone?.invoke(true, null)
            } else {
                val err = resp?.optString("error") ?: "Connection failed"
                if (pairToken == null) recordConnectionFailure(host.id, err)
                if (err.contains("Unrecognized client key")) {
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

    // Each saved host gets its next attempt after the previous one finishes. Removing a host,
    // backgrounding the activity, or starting an explicit attempt cancels its pending timer.
    if (resumed && screen != ActiveScreen.PAIR) {
        hosts.forEach { host ->
            key(host.id) {
                val schedule = reconnects[host.id] ?: ReconnectSchedule()
                if (host.id !in connIds && host.id !in connectingIds && schedule.nextAttemptAt != null) {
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

    // Handle bastion://pair?... deep links both on cold launch AND when app is already running (onNewIntent!)
    LaunchedEffect(deepLinkPairUri) {
        val uri = deepLinkPairUri ?: return@LaunchedEffect
        onConsumeDeepLink()
        showSetupGuide = false
        openPairScreen()
        val parsedRaw = BastionNative.parsePairUri(uri)
        val parsed = runCatching { JSONObject(parsedRaw) }.getOrNull()
        if (parsed != null && parsed.optBoolean("ok", false)) {
            val p = parsed.getJSONObject("payload")
            val newHost = hostFromUri(p)
            val tok = p.optString("pair_token")
            pairBusy = true
            connectAgentHost(newHost, pairToken = tok) { ok, err ->
                pairBusy = false
                if (ok) {
                    finishPair(newHost)
                } else {
                    pairError = err ?: "Pairing failed"
                    screen = ActiveScreen.PAIR
                }
            }
        } else {
            pairError = parsed?.optString("error") ?: "Invalid pairing URI"
        }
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
                                    syncLocalShellHosts()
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
            delay(if (screen == ActiveScreen.TERMINAL) 16L else 120L)
        }
    }

    fun openLocalShellTab() {
        val tid = BastionNative.termCreate(96, 36)
        localLineBuffers[tid] = StringBuilder()
        val banner = "\u001B[1;38;2;242;241;248mBASTION\u001B[0m \u001B[38;2;154;159;165m· Android diagnostics (type 'help')\u001B[0m\r\n" +
            "\u001B[1;38;2;154;150;214mbastion\u001B[0m \u001B[38;2;154;159;165m~\u001B[0m \u001B[1;38;2;103;197;135m>\u001B[0m "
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
            title = "${host.name}:$label",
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
                val buf = localLineBuffers.getOrPut(tab.termId) { StringBuilder() }
                for (point in bytes.toString(Charsets.UTF_8).codePoints().toArray()) {
                    when (point) {
                        0x0D, 0x0A -> {
                            BastionNative.termFeed(tab.termId, "\r\n".toByteArray())
                            val cmd = buf.toString()
                            buf.clear()
                            history = store.pushHistory(cmd)
                            BastionNative.localShellExec(tab.termId, cmd)
                        }
                        0x7F, 0x08 -> {
                            if (buf.isNotEmpty()) {
                                buf.delete(buf.offsetByCodePoints(buf.length, -1), buf.length)
                                BastionNative.termFeed(tab.termId, "\u0008 \u0008".toByteArray())
                            }
                        }
                        0x03 -> {
                            buf.clear()
                            BastionNative.termFeed(
                                tab.termId,
                                "^C\r\n\u001B[1;38;2;154;150;214mbastion\u001B[0m \u001B[38;2;154;159;165m~\u001B[0m \u001B[1;38;2;103;197;135m>\u001B[0m ".toByteArray()
                            )
                        }
                        else -> {
                            if (!Character.isISOControl(point)) {
                                val text = String(Character.toChars(point))
                                buf.append(text)
                                BastionNative.termFeed(tab.termId, text.toByteArray(Charsets.UTF_8))
                            }
                        }
                    }
                }
                renderTick++
                return true
            }
        }
    }

    val activeTab = tabs.find { it.termId == activeTermId }
    fun currentLine(tab: TerminalTab): CommandLine? {
        if (screen != ActiveScreen.TERMINAL || activeTermId != tab.termId ||
            tab.state != SessionState.ATTACHED || tab.closePending ||
            tabs.none { it == tab }) return null
        val text = if (tab.kind == SessionKind.LOCAL) localLineBuffers[tab.termId]?.toString()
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
                openPairScreen()
            }
        ) else DeckScreen(
            hosts = hosts,
            selectedHostId = selectedHostId,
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
            onSelectHost = { selectedHostId = it },
            onToggleStyle = {
                renderStyle = if (renderStyle == RenderStyle.BRAILLE) RenderStyle.HYBRID else RenderStyle.BRAILLE
                store.setPreferredStyle(renderStyle)
            },
            onToggleMotion = {
                magicPulse = !magicPulse
                store.setMagicPulse(magicPulse)
            },
            onOpenPair = ::openPairScreen,
            onOpenSetupGuide = { showSetupGuide = true },
            onResume = {
                resumeTab?.let { activeTermId = it.termId; screen = ActiveScreen.TERMINAL }
            },
            onOpenTerminalTab = { screen = ActiveScreen.TERMINAL },
            onLaunchLocalShell = { openLocalShellTab() },
            onConnectHost = { connectAgentHost(it) },
            onLaunchHostShell = { h, sid, cmd, isHar -> openHostShellTab(h, sid, cmd, isHar) },
            onLaunchHttpHarness = { h, har ->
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
                    val message = if (sent) "Wake packet sent to " + h.name else "Could not send wake packet."
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onDeleteHost = { h ->
                changeHosts({ entries -> entries.filterNot { it.id == h.id } }) {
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
            tabs = tabs,
            hosts = hosts,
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
            history = history,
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
                    SessionKind.LOCAL -> BastionNative.termResize(tab.termId, cols, rows)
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
                store.saveMacros(updated)
            },
            onDeleteMacro = { macro ->
                val updated = macros.filterNot { it.name == macro.name && it.command == macro.command }
                macros = updated
                store.saveMacros(updated)
            },
            onRunHistory = { tab, cmd ->
                sendBytesToTab(tab, cmd.toByteArray(Charsets.UTF_8))
            }
        )

        ActiveScreen.PAIR -> PairScreen(
            busy = pairBusy,
            errorMsg = pairError,
            onPairUri = { uri ->
                val parsedRaw = BastionNative.parsePairUri(uri)
                val parsed = runCatching { JSONObject(parsedRaw) }.getOrNull()
                if (parsed == null || !parsed.optBoolean("ok", false)) {
                    pairError = parsed?.optString("error") ?: "Invalid pairing URI"
                    return@PairScreen
                }
                val p = parsed.getJSONObject("payload")
                val newHost = hostFromUri(p)
                val tok = p.optString("pair_token")
                pairBusy = true
                pairError = null
                connectAgentHost(newHost, pairToken = tok) { ok, err ->
                    pairBusy = false
                    if (ok) {
                        finishPair(newHost)
                    } else {
                        pairError = err ?: "Pairing failed"
                    }
                }
            },
            onClose = { screen = ActiveScreen.DECK }
        )

        ActiveScreen.HTTP_HARNESS -> {
            val h = activeHttpHost
            val har = activeHttpHarness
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
