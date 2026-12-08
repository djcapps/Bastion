package com.bastion.app

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bastion.app.data.*
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.screens.*
import com.bastion.app.ui.theme.BastionTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private enum class ActiveScreen { DECK, TERMINAL, PAIR, HTTP_HARNESS, CHARACTERS }

class MainActivity : ComponentActivity() {
    private val deepLinkPairUri = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = BastionStore(applicationContext)
        deepLinkPairUri.value = intent?.dataString?.takeIf { it.startsWith("bastion://pair?") }

        setContent {
            BastionTheme {
                BastionAppRoot(
                    context = applicationContext,
                    store = store,
                    deepLinkPairUri = deepLinkPairUri.value,
                    onConsumeDeepLink = { deepLinkPairUri.value = null }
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
    val (clientSecretHex, _) = remember { store.getOrCreateKeypair() }
    val charRegistry = remember { CharacterRegistry(context) }

    var screen by remember { mutableStateOf(ActiveScreen.DECK) }
    var characters by remember { mutableStateOf(charRegistry.loadAll()) }
    var selectedCharId by remember { mutableStateOf(charRegistry.getSelectedId()) }
    val activeCharacter = characters.find { it.id == selectedCharId } ?: characters.first()
    var studioUrl by remember { mutableStateOf(charRegistry.getStudioUrl()) }
    var hosts by remember { mutableStateOf(store.loadHosts()) }
    var selectedHostId by remember { mutableStateOf<String?>(hosts.firstOrNull()?.id) }
    var renderStyle by remember { mutableStateOf(store.getPreferredStyle()) }
    var magicPulse by remember { mutableStateOf(store.getMagicPulse()) }
    var termFontSp by remember { mutableFloatStateOf(store.getTermFontSp()) }
    var macros by remember { mutableStateOf(store.loadMacros()) }
    var history by remember { mutableStateOf(store.loadHistory()) }

    // Android Back gesture/button returns cleanly to Deck instead of exiting the app
    BackHandler(enabled = screen != ActiveScreen.DECK) {
        screen = ActiveScreen.DECK
    }

    // Live connection & telemetry state keyed by SavedHost.id
    val connIds = remember { mutableStateMapOf<String, Long>() }
    val snapshots = remember { mutableStateMapOf<String, HostSnapshotData>() }
    val activeEndpoints = remember { mutableStateMapOf<String, String>() }
    val connectingIds = remember { mutableStateListOf<String>() }
    val hostErrors = remember { mutableStateMapOf<String, String>() }

    // Multi-tab terminal state
    val tabs = remember { mutableStateListOf<TerminalTab>() }
    var activeTermId by remember { mutableStateOf<Long?>(null) }
    var renderTick by remember { mutableLongStateOf(0L) }
    var suggestions by remember { mutableStateOf<List<CompletionSuggestion>>(emptyList()) }
    var replaceStart by remember { mutableIntStateOf(0) }
    val localLineBuffers = remember { mutableMapOf<Long, StringBuilder>() }

    // Pair screen state
    var pairBusy by remember { mutableStateOf(false) }
    var pairError by remember { mutableStateOf<String?>(null) }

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

    fun connectAgentHost(host: SavedHost, pairToken: String? = null, onDone: ((Boolean, String?) -> Unit)? = null) {
        if (connectingIds.contains(host.id)) return
        connectingIds.add(host.id)
        hostErrors.remove(host.id)
        scope.launch {
            val spec = JSONObject().apply {
                put("endpoints", JSONArray(host.endpoints()))
                put("port", host.port)
                put("cert_sha256", host.certSha256)
                put("client_secret_hex", clientSecretHex)
                put("device_name", Build.MODEL)
                if (!pairToken.isNullOrBlank()) put("pair_token", pairToken)
            }.toString()

            val respRaw = withContext(Dispatchers.IO) { BastionNative.agentConnect(spec) }
            connectingIds.remove(host.id)
            val resp = runCatching { JSONObject(respRaw) }.getOrNull()
            if (resp != null && resp.optBoolean("ok", false)) {
                val cid = resp.getLong("conn_id")
                connIds[host.id] = cid
                activeEndpoints[host.id] = resp.optString("active_endpoint", host.primaryEndpoint())
                val snapObj = resp.optJSONObject("snapshot")
                if (snapObj != null) {
                    snapshots[host.id] = HostSnapshotData.fromJson(snapObj)
                }
                syncLocalShellHosts()
                onDone?.invoke(true, null)
            } else {
                val err = resp?.optString("error") ?: "Connection failed"
                hostErrors[host.id] = err
                onDone?.invoke(false, err)
            }
        }
    }

    // Auto-connect saved bastion-agent hosts on launch & whenever app resumes (Wi-Fi <-> Tailscale switch!)
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestHosts by rememberUpdatedState(hosts)
    LaunchedEffect(Unit) {
        syncLocalShellHosts()
        hosts.filter { it.kind == HostKind.AGENT }.forEach { connectAgentHost(it) }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                latestHosts
                    .filter { it.kind == HostKind.AGENT && !connIds.containsKey(it.id) && !connectingIds.contains(it.id) }
                    .forEach { connectAgentHost(it) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Handle bastion://pair?... deep links both on cold launch AND when app is already running (onNewIntent!)
    LaunchedEffect(deepLinkPairUri) {
        val uri = deepLinkPairUri ?: return@LaunchedEffect
        onConsumeDeepLink()
        val parsedRaw = BastionNative.parsePairUri(uri)
        val parsed = runCatching { JSONObject(parsedRaw) }.getOrNull()
        if (parsed != null && parsed.optBoolean("ok", false)) {
            val p = parsed.getJSONObject("payload")
            val newHost = savedHostFromPairPayload(p)
            val tok = p.optString("pair_token")
            connectAgentHost(newHost, pairToken = tok) { ok, err ->
                if (ok) {
                    val updated = hosts.filterNot { it.name == newHost.name } + newHost
                    hosts = updated
                    store.saveHosts(updated)
                    selectedHostId = newHost.id
                    syncLocalShellHosts()
                    screen = ActiveScreen.DECK
                } else {
                    pairError = err ?: "Pairing failed"
                    screen = ActiveScreen.PAIR
                }
            }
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
                            "pty_dirty" -> dirty = true
                            "snapshot" -> {
                                val cid = ev.optLong("conn_id")
                                val hid = connIds.entries.find { it.value == cid }?.key
                                val sObj = ev.optJSONObject("snapshot")
                                if (hid != null && sObj != null) {
                                    snapshots[hid] = HostSnapshotData.fromJson(sObj)
                                    syncLocalShellHosts()
                                }
                            }
                            "disconnected" -> {
                                val cid = ev.optLong("conn_id")
                                val hid = connIds.entries.find { it.value == cid }?.key
                                if (hid != null) {
                                    connIds.remove(hid)
                                    snapshots.remove(hid)
                                    hostErrors[hid] = ev.optString("reason", "Disconnected")
                                    syncLocalShellHosts()
                                    // Smooth exponential-backoff auto-reconnect (handles Wi-Fi <-> 5G/Tailscale handoff)
                                    scope.launch {
                                        val delays = longArrayOf(2500L, 5000L, 10000L)
                                        for (waitMs in delays) {
                                            delay(waitMs)
                                            if (connIds.containsKey(hid) || connectingIds.contains(hid)) break
                                            val target = latestHosts.find { it.id == hid } ?: break
                                            connectAgentHost(target)
                                        }
                                    }
                                }
                            }
                            "shell_closed" -> {
                                val sid = ev.optString("session_id").toLongOrNull()
                                if (sid != null) {
                                    BastionNative.termFeed(
                                        sid,
                                        "\r\n\u001B[38;2;154;159;165m[session exited]\u001B[0m\r\n".toByteArray()
                                    )
                                    dirty = true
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
        val banner = "\u001B[1;38;2;242;241;248mBASTION\u001B[0m \u001B[38;2;154;159;165m· local shell (type 'help')\u001B[0m\r\n" +
            "\u001B[1;38;2;154;150;214mbastion\u001B[0m \u001B[38;2;154;159;165m~\u001B[0m \u001B[1;38;2;103;197;135m>\u001B[0m "
        BastionNative.termFeed(tid, banner.toByteArray())
        val tab = TerminalTab(termId = tid, title = "local", kind = SessionKind.LOCAL)
        tabs.add(tab)
        activeTermId = tid
        suggestions = emptyList()
        renderTick++
        screen = ActiveScreen.TERMINAL
    }

    fun openHostShellTab(host: SavedHost, shellId: String, command: String?, isHarness: Boolean) {
        if (host.kind == HostKind.SSH) {
            val tid = BastionNative.termCreate(96, 36)
            BastionNative.termFeed(
                tid,
                "\u001B[38;2;154;159;165mConnecting SSH ${host.sshUser}@${host.primaryEndpoint()}:${host.port}...\u001B[0m\r\n".toByteArray()
            )
            val tab = TerminalTab(
                termId = tid,
                title = "${host.name}:ssh",
                kind = SessionKind.SSH,
                hostId = host.id,
                shellId = "ssh"
            )
            tabs.add(tab)
            activeTermId = tid
            renderTick++
            screen = ActiveScreen.TERMINAL
            scope.launch {
                val spec = JSONObject().apply {
                    put("host", host.primaryEndpoint())
                    put("port", host.port)
                    put("username", host.sshUser)
                    put("password", host.sshPassword)
                    put("private_key_pem", host.sshKeyPem)
                    put("cols", 96)
                    put("rows", 36)
                }.toString()
                val raw = withContext(Dispatchers.IO) { BastionNative.sshConnect(tid, spec) }
                val res = runCatching { JSONObject(raw) }.getOrNull()
                if (res != null && res.optBoolean("ok", false)) {
                    val sid = res.getLong("ssh_id")
                    val idx = tabs.indexOfFirst { it.termId == tid }
                    if (idx >= 0) tabs[idx] = tabs[idx].copy(sshId = sid)
                } else {
                    val err = res?.optString("error") ?: "SSH failed"
                    BastionNative.termFeed(tid, "\u001B[38;2;224;108;117m$err\u001B[0m\r\n".toByteArray())
                    renderTick++
                }
            }
            return
        }

        val cid = connIds[host.id]
        if (cid == null) {
            connectAgentHost(host) { ok, _ ->
                if (ok) openHostShellTab(host, shellId, command, isHarness)
            }
            return
        }
        val tid = BastionNative.termCreate(96, 36)
        val snap = snapshots[host.id]
        val cwd = snap?.defaultCwd ?: ""
        val label = command ?: shellId
        val tab = TerminalTab(
            termId = tid,
            title = "${host.name}:$label",
            kind = SessionKind.AGENT,
            hostId = host.id,
            connId = cid,
            shellId = shellId,
            cwd = cwd,
            isHarness = isHarness
        )
        tabs.add(tab)
        activeTermId = tid
        suggestions = emptyList()
        renderTick++
        screen = ActiveScreen.TERMINAL
        BastionNative.agentOpenShell(cid, tid, shellId, cwd, command ?: "", 96, 36)
    }

    fun sendBytesToTab(tab: TerminalTab, bytes: ByteArray) {
        when (tab.kind) {
            SessionKind.AGENT -> {
                if (tab.connId > 0L) BastionNative.agentSendInput(tab.connId, tab.termId, bytes)
            }
            SessionKind.SSH -> {
                if (tab.sshId > 0L) BastionNative.sshSendInput(tab.sshId, bytes)
            }
            SessionKind.LOCAL -> {
                val buf = localLineBuffers.getOrPut(tab.termId) { StringBuilder() }
                for (b in bytes) {
                    when (b.toInt()) {
                        0x0D, 0x0A -> {
                            BastionNative.termFeed(tab.termId, "\r\n".toByteArray())
                            val cmd = buf.toString()
                            buf.clear()
                            history = store.pushHistory(cmd)
                            BastionNative.localShellExec(tab.termId, cmd)
                            suggestions = emptyList()
                        }
                        0x7F, 0x08 -> {
                            if (buf.isNotEmpty()) {
                                buf.deleteCharAt(buf.length - 1)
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
                            if (b.toInt() in 32..126) {
                                val ch = b.toInt().toChar()
                                buf.append(ch)
                                BastionNative.termFeed(tab.termId, byteArrayOf(b))
                            }
                        }
                    }
                }
                renderTick++
            }
        }
    }

    fun requestTabCompletion(tab: TerminalTab) {
        when (tab.kind) {
            SessionKind.LOCAL -> {
                val line = localLineBuffers[tab.termId]?.toString() ?: ""
                val raw = BastionNative.localShellComplete(line)
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
                replaceStart = obj.optInt("replace_start", 0)
                suggestions = parseCompletions(obj.optJSONArray("items"))
            }
            SessionKind.AGENT -> {
                if (tab.connId <= 0L) return
                // Extract active command text after the shell prompt (`>`, `$`, `#`)
                val rawLine = BastionNative.termCurrentLine(tab.termId)
                val cmdLine = extractCommandAfterPrompt(rawLine)
                if (cmdLine.isBlank()) {
                    // Send raw Tab if prompt is empty
                    BastionNative.agentSendInput(tab.connId, tab.termId, byteArrayOf('\t'.code.toByte()))
                    return
                }
                scope.launch {
                    val resRaw = withContext(Dispatchers.IO) {
                        BastionNative.agentComplete(tab.connId, tab.shellId, cmdLine, cmdLine.length, tab.cwd)
                    }
                    val obj = runCatching { JSONObject(resRaw) }.getOrNull()
                    val parsed = parseCompletions(obj?.optJSONArray("items"))
                    if (parsed.isNotEmpty()) {
                        replaceStart = obj?.optInt("replace_start", cmdLine.length) ?: cmdLine.length
                        suggestions = parsed
                    } else {
                        // Fall back to native shell Tab if no structured candidates returned
                        BastionNative.agentSendInput(tab.connId, tab.termId, byteArrayOf('\t'.code.toByte()))
                    }
                }
            }
            SessionKind.SSH -> {
                if (tab.sshId > 0L) BastionNative.sshSendInput(tab.sshId, byteArrayOf('\t'.code.toByte()))
            }
        }
    }

    fun applySuggestion(tab: TerminalTab, item: CompletionSuggestion) {
        when (tab.kind) {
            SessionKind.LOCAL -> {
                val buf = localLineBuffers.getOrPut(tab.termId) { StringBuilder() }
                val erase = (buf.length - replaceStart).coerceAtLeast(0)
                repeat(erase) {
                    buf.deleteCharAt(buf.length - 1)
                    BastionNative.termFeed(tab.termId, "\u0008 \u0008".toByteArray())
                }
                buf.append(item.insertText)
                BastionNative.termFeed(tab.termId, item.insertText.toByteArray())
                suggestions = emptyList()
                renderTick++
            }
            SessionKind.AGENT -> {
                val rawLine = BastionNative.termCurrentLine(tab.termId)
                val cmdLine = extractCommandAfterPrompt(rawLine)
                val erase = (cmdLine.length - replaceStart).coerceAtLeast(0)
                val payload = ByteArray(erase) { 0x08 } + item.insertText.toByteArray(Charsets.UTF_8)
                BastionNative.agentSendInput(tab.connId, tab.termId, payload)
                suggestions = emptyList()
            }
            SessionKind.SSH -> {
                BastionNative.sshSendInput(tab.sshId, item.insertText.toByteArray(Charsets.UTF_8))
                suggestions = emptyList()
            }
        }
    }

    when (screen) {
        ActiveScreen.DECK -> DeckScreen(
            hosts = hosts,
            selectedHostId = selectedHostId,
            snapshots = snapshots,
            activeEndpoints = activeEndpoints,
            connectingHostIds = connectingIds.toSet(),
            hostErrors = hostErrors,
            activeCharacter = activeCharacter,
            renderStyle = renderStyle,
            magicPulse = magicPulse,
            activeTabCount = tabs.size,
            phoneMemSummary = phoneMemSummary,
            phoneStorageSummary = phoneStorageSummary,
            onSelectHost = { selectedHostId = it },
            onToggleStyle = {
                renderStyle = if (renderStyle == RenderStyle.BRAILLE) RenderStyle.HYBRID else RenderStyle.BRAILLE
                store.setPreferredStyle(renderStyle)
            },
            onTogglePulse = {
                magicPulse = !magicPulse
                store.setMagicPulse(magicPulse)
            },
            onOpenCharacters = {
                characters = charRegistry.loadAll()
                screen = ActiveScreen.CHARACTERS
            },
            onOpenPair = {
                pairError = null
                screen = ActiveScreen.PAIR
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
                scope.launch(Dispatchers.IO) {
                    h.macs.forEach { BastionNative.sendWol(it) }
                }
            },
            onDeleteHost = { h ->
                connIds.remove(h.id)?.let { cid -> BastionNative.agentDisconnect(cid) }
                val updated = hosts.filterNot { it.id == h.id }
                hosts = updated
                store.saveHosts(updated)
                snapshots.remove(h.id)
                hostErrors.remove(h.id)
                if (selectedHostId == h.id) selectedHostId = updated.firstOrNull()?.id
                syncLocalShellHosts()
            }
        )

        ActiveScreen.TERMINAL -> TerminalScreen(
            tabs = tabs,
            activeTermId = activeTermId,
            renderTick = renderTick,
            fontSp = termFontSp,
            suggestions = suggestions,
            macros = macros,
            history = history,
            onSelectTab = {
                activeTermId = it
                suggestions = emptyList()
            },
            onCloseTab = { tid ->
                val closing = tabs.find { it.termId == tid }
                if (closing != null) {
                    when (closing.kind) {
                        SessionKind.AGENT -> if (closing.connId > 0L) BastionNative.agentCloseShell(closing.connId, closing.termId)
                        SessionKind.SSH -> if (closing.sshId > 0L) BastionNative.sshClose(closing.sshId)
                        SessionKind.LOCAL -> Unit
                    }
                    BastionNative.termDestroy(closing.termId)
                }
                tabs.removeAll { it.termId == tid }
                localLineBuffers.remove(tid)
                if (activeTermId == tid) activeTermId = tabs.lastOrNull()?.termId
                if (tabs.isEmpty()) screen = ActiveScreen.DECK
            },
            onNewLocalTab = { openLocalShellTab() },
            onBackToDeck = { screen = ActiveScreen.DECK },
            onFontSpChange = { sp ->
                termFontSp = sp
                store.setTermFontSp(sp)
            },
            onGridResized = { tab, cols, rows ->
                when (tab.kind) {
                    SessionKind.LOCAL -> BastionNative.termResize(tab.termId, cols, rows)
                    SessionKind.AGENT -> BastionNative.agentResizePty(tab.connId, tab.termId, cols, rows)
                    SessionKind.SSH -> if (tab.sshId > 0L) BastionNative.sshResize(tab.sshId, tab.termId, cols, rows)
                }
                renderTick++
            },
            onSendBytes = { tab, bytes -> sendBytesToTab(tab, bytes) },
            onRequestComplete = { tab -> requestTabCompletion(tab) },
            onApplySuggestion = { tab, item -> applySuggestion(tab, item) },
            onRunMacro = { tab, macro ->
                history = store.pushHistory(macro.command)
                sendBytesToTab(tab, (macro.command + "\r").toByteArray(Charsets.UTF_8))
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
            },
            onPasteClipboard = { tab ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!clip.isNullOrEmpty()) {
                    sendBytesToTab(tab, clip.replace("\r\n", "\r").replace("\n", "\r").toByteArray(Charsets.UTF_8))
                }
            },
            onCopyViewport = { tab ->
                val visible = BastionNative.termVisibleText(tab.termId)
                if (visible.isNotEmpty()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Bastion terminal", visible))
                }
            },
            onSendPromptLine = { tab, line ->
                history = store.pushHistory(line)
                sendBytesToTab(tab, (line + "\r").toByteArray(Charsets.UTF_8))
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
                val newHost = savedHostFromPairPayload(p)
                val tok = p.optString("pair_token")
                pairBusy = true
                pairError = null
                connectAgentHost(newHost, pairToken = tok) { ok, err ->
                    pairBusy = false
                    if (ok) {
                        val updated = hosts.filterNot { it.name == newHost.name } + newHost
                        hosts = updated
                        store.saveHosts(updated)
                        selectedHostId = newHost.id
                        syncLocalShellHosts()
                        screen = ActiveScreen.DECK
                    } else {
                        pairError = err ?: "Pairing failed"
                    }
                }
            },
            onAddSshHost = { h ->
                val updated = hosts + h
                hosts = updated
                store.saveHosts(updated)
                selectedHostId = h.id
                syncLocalShellHosts()
                screen = ActiveScreen.DECK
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

        ActiveScreen.CHARACTERS -> CharactersScreen(
            characters = characters,
            selectedChar = activeCharacter,
            renderStyle = renderStyle,
            magicPulse = magicPulse,
            initialStudioUrl = studioUrl,
            registry = charRegistry,
            onSelectChar = { entry ->
                selectedCharId = entry.id
                charRegistry.setSelectedId(entry.id)
            },
            onDeleteChar = { entry ->
                charRegistry.deleteCustomCharacter(entry.id)
                characters = charRegistry.loadAll()
                selectedCharId = charRegistry.getSelectedId()
            },
            onCharacterInstalled = { entry ->
                characters = charRegistry.loadAll()
                selectedCharId = entry.id
                charRegistry.setSelectedId(entry.id)
            },
            onSaveStudioUrl = { url ->
                studioUrl = url
                charRegistry.setStudioUrl(url)
            },
            onToggleStyle = {
                renderStyle = if (renderStyle == RenderStyle.BRAILLE) RenderStyle.HYBRID else RenderStyle.BRAILLE
                store.setPreferredStyle(renderStyle)
            },
            onClose = { screen = ActiveScreen.DECK }
        )
    }
}

private fun savedHostFromPairPayload(p: JSONObject): SavedHost {
    fun listOf(key: String): List<String> {
        val arr = p.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() && s != "null" } }
    }
    return SavedHost(
        id = UUID.randomUUID().toString(),
        name = p.getString("host_name"),
        kind = HostKind.AGENT,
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

private fun parseCompletions(arr: JSONArray?): List<CompletionSuggestion> {
    if (arr == null) return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        CompletionSuggestion(
            insertText = o.optString("insert_text"),
            displayText = o.optString("display_text"),
            kind = o.optString("kind", "cmd"),
            detail = o.optString("detail").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

private fun extractCommandAfterPrompt(line: String): String {
    for (marker in listOf("❯ ", "> ", "$ ", "# ", "❯", ">")) {
        val idx = line.lastIndexOf(marker)
        if (idx >= 0) {
            return line.substring(idx + marker.length)
        }
    }
    return line.trimStart()
}

private fun readPhoneMem(context: Context): String {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    val totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
    val usedGb = (mi.totalMem - mi.availMem) / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f / %.1f GB", usedGb, totalGb)
}

private fun readPhoneStorage(): String {
    val stat = StatFs(Environment.getDataDirectory().path)
    val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
    val usedGb = (stat.totalBytes - stat.availableBytes) / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.0f / %.0f GB", usedGb, totalGb)
}
