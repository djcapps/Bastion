package com.bastion.app.ui.screens

import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bastion.app.BuildConfig
import com.bastion.app.data.*
import com.bastion.app.ui.components.*
import com.bastion.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DeckScreen(
    hosts: List<SavedHost>,
    selectedHostId: String?,
    pending: SavedHost?,
    pendingStatus: String?,
    onResumePair: () -> Unit,
    onDiscardPair: (() -> Unit)?,
    snapshots: Map<String, HostSnapshotData>,
    connectedIds: Set<String>,
    connectingHostIds: Set<String>,
    hostErrors: Map<String, String>,
    appearance: DeckAppearance,
    renderStyle: RenderStyle,
    animate: Boolean,
    resumeAvailable: Boolean,
    activeTabCount: Int,
    phoneMemSummary: String,
    phoneStorageSummary: String,
    onSelectHost: (String) -> Unit,
    onToggleStyle: () -> Unit,
    onToggleMotion: () -> Unit,
    onOpenPair: () -> Unit,
    onOpenSetupGuide: () -> Unit,
    onResume: () -> Unit,
    onOpenTerminalTab: () -> Unit,
    onLaunchLocalShell: () -> Unit,
    onConnectHost: (SavedHost) -> Unit,
    onDesktop: (SavedHost) -> Unit,
    onLaunchHostShell: (SavedHost, String, String?, Boolean) -> Unit,
    onLaunchHttpHarness: (SavedHost, HarnessOption) -> Unit,
    onWakeHost: (SavedHost) -> Unit,
    onEditHost: (SavedHost, String?, String?) -> Unit,
    onDeleteHost: (SavedHost) -> Unit
) {
    val host = hosts.find { it.id == selectedHostId } ?: hosts.firstOrNull()
    val tag = remember(host, hosts) { host?.displayTag(hosts) }
    val snap = snapshots[host?.id]
    val identity = snap?.reportedOs ?: host?.reportedOs
    val logo = remember(identity, host?.os) { HostOsLogo.forHost(identity?.id, identity?.name, host?.os) }
    val osLabel = identity?.name?.let { if (it.equals(logo.label, true)) logo.label else it }
        ?: if (logo == HostOsLogo.UNKNOWN || logo == HostOsLogo.LINUX) {
            (identity?.id ?: host?.os)?.takeIf {
                it.isNotBlank() && !it.equals("null", true) && !it.equals("unknown", true) && !it.equals("linux", true)
            } ?: logo.label
        } else logo.label
    val online = host != null && host.id in connectedIds
    val busy = host?.id in connectingHostIds
    val error = hostErrors[host?.id]
    var menu by remember { mutableStateOf(false) }
    var switcher by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var editing by remember(host?.id) { mutableStateOf(false) }
    var removing by remember(host?.id) { mutableStateOf(false) }
    var defaultMode by remember { mutableStateOf(appearance.mode) }
    var hostMode by remember(host?.id) { mutableStateOf(host?.let { appearance.hostMode(it.id) }) }
    val mode = hostMode ?: defaultMode
    var custom by remember(host?.id) { mutableStateOf(host?.let { appearance.mark(it.id) }) }
    val allowMotion = systemMotionEnabled()
    val width = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val compactArtwork = width < 360 || fontScale > 1.3f
    val stackActions = width / fontScale < 250f
    val deckScroll = key(host?.id) { rememberScrollState() }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    Column(Modifier.fillMaxSize().background(BastionColors.Void).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if ((hosts.size > 1 && activeTabCount > 0) ||
                (compactArtwork && (hosts.size > 1 || activeTabCount > 0))) "Deck" else "Workstations",
                style = BastionType.Heading, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (activeTabCount > 0) {
                TextButton(onClick = onOpenTerminalTab) { Text("Tabs ($activeTabCount)", style = BastionType.Term) }
            }
            if (hosts.size > 1) Box {
                if (compactArtwork) IconButton(onClick = { switcher = true }) {
                    Icon(Icons.Outlined.SwapHoriz, "Switch host")
                } else TextButton(onClick = { switcher = true }) { Text("Switch host") }
                DropdownMenu(switcher, { switcher = false }, border = glassBorder, shape = BastionShapes.RadiusSm) {
                    hosts.forEach { item ->
                        val connected = item.id in connectedIds
                        val state = when {
                            connected -> "Online"
                            item.id in connectingHostIds -> "Connecting"
                            else -> "Offline"
                        }
                        DropdownMenuItem(
                            text = {
                                Column(Modifier.padding(vertical = 8.dp)) {
                                    Text(item.displayLabel(hosts), style = BastionType.Term, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                    Text("$state · " + item.primaryEndpoint(), style = BastionType.TermSm,
                                        color = if (connected) BastionColors.StatusOnline else BastionColors.Steel300)
                                }
                            },
                            trailingIcon = if (item.id == host?.id) { { Icon(Icons.Outlined.Check, "Selected") } } else null,
                            onClick = { switcher = false; onSelectHost(item.id) }
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Deck options", tint = BastionColors.Bone) }
                DropdownMenu(menu, { menu = false }, border = glassBorder, shape = BastionShapes.RadiusSm) {
                    DropdownMenuItem({ Text("Appearance") }, { menu = false; settings = true })
                    DropdownMenuItem({ Text("Setup guide") }, { menu = false; onOpenSetupGuide() })
                    if (host != null) {
                        DropdownMenuItem({ Text("Edit workstation") }, { menu = false; editing = true })
                        DropdownMenuItem({ Text("Pair workstation") }, { menu = false; onOpenPair() })
                        DropdownMenuItem({ Text("Local console") }, { menu = false; onLaunchLocalShell() })
                        if (host.macs.isNotEmpty()) DropdownMenuItem({ Text("Wake workstation") }, { menu = false; onWakeHost(host) })
                        DropdownMenuItem({ Text("Remove workstation") }, { menu = false; removing = true })
                    }
                    if (activeTabCount > 0) DropdownMenuItem({ Text("Terminal tabs ($activeTabCount)") }, { menu = false; onOpenTerminalTab() })
                    DropdownMenuItem({ Text("Privacy policy") }, {
                        menu = false
                        try {
                            uriHandler.openUri("https://djcapps.github.io/Bastion/privacy.html")
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, "Read the policy at djcapps.github.io/Bastion/privacy.html", Toast.LENGTH_LONG).show()
                        }
                    })
                }
            }
        }
        HorizontalDivider(color = BastionColors.Hairline)
        val overview: @Composable ColumnScope.() -> Unit = {
            if (pending != null) {
                BastionCard(Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                    Text("Pairing · " + pending.label, style = BastionType.Heading)
                    Text(pendingStatus ?: "Waiting for the computer", style = BastionType.Body)
                    Row {
                        TextButton(onClick = onResumePair) { Text("View pairing") }
                        if (onDiscardPair != null) TextButton(onClick = onDiscardPair) { Text("Discard") }
                    }
                }
            }
            if (host == null) {
                if (pending == null) {
                    if (mode == ArtMode.COMPACT) DeckMark(renderStyle, Modifier.size(54.dp))
                    Text("Pair your workstation", style = BastionType.Display)
                    Text("Scan the code from Bastion Agent to open a remote desktop or shell and see live hardware readings.", style = BastionType.Body)
                    GlassAction("Pair workstation", onClick = onOpenPair)
                }
                TextButton(onClick = onLaunchLocalShell) { Text("Local console") }
                HorizontalDivider(color = BastionColors.Hairline)
                Text("THIS PHONE", style = BastionType.Overline)
                Reading("Memory", phoneMemSummary)
                Reading("Storage", phoneStorageSummary)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (mode == ArtMode.COMPACT) DeckMark(renderStyle, Modifier.size(34.dp), custom)
                            Text(host.label, style = BastionType.Display, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (tag != null) {
                            Text(tag + " · " + host.primaryEndpoint(), style = BastionType.TermSm,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = BastionColors.Steel300)
                        }
                        Text(osLabel, style = BastionType.Term, color = BastionColors.Steel300)
                        Text(when {
                            online -> "Connected · verified agent"
                            busy && error != null -> "Reconnecting…"
                            busy -> "Connecting…"
                            else -> appearance.lastSeen(host.id).takeIf { it > 0 }?.let {
                                val now = System.currentTimeMillis()
                                if (now - it < DateUtils.MINUTE_IN_MILLIS) "Last seen just now"
                                else "Last seen " + DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS)
                            } ?: "Disconnected"
                        }, style = BastionType.TermSm, color = if (online) BastionColors.StatusOnline else BastionColors.Steel300)
                    }
                    if (mode != ArtMode.OFF) {
                        HostOsArtwork(logo, osLabel, host, snap, if (compactArtwork) 68.dp else 90.dp)
                    }
                }
                val actions: @Composable (Modifier) -> Unit = { slot ->
                    DeckAction(slot, "Desktop", "RDP · " + (host.rdpPort ?: 3389), Icons.Outlined.DesktopWindows,
                        enabled = true, onClick = { onDesktop(host) })
                    val action = when {
                        resumeAvailable -> "Resume"
                        online || busy -> "Shell"
                        else -> "Retry"
                    }
                    val detail = when {
                        busy -> "Connecting…"
                        resumeAvailable -> if (online) "Terminal" else "Reconnect"
                        online -> snap?.shells?.firstOrNull()?.label ?: "Unavailable"
                        else -> "Host agent"
                    }
                    DeckAction(slot, action, detail,
                        if (online || resumeAvailable) Icons.Outlined.Terminal else Icons.Outlined.Refresh,
                        enabled = resumeAvailable || (!busy && (!online || !snap?.shells.isNullOrEmpty()))) {
                        when {
                            resumeAvailable -> onResume()
                            !online -> onConnectHost(host)
                            else -> snap?.shells?.firstOrNull()?.let { onLaunchHostShell(host, it.id, null, false) }
                        }
                    }
                }
                if (stackActions) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions(Modifier.fillMaxWidth())
                } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    actions(Modifier.weight(1f).fillMaxHeight())
                }
                if (!error.isNullOrBlank() && !online) {
                    Column {
                        Text(savedConnectionMessage(error), style = BastionType.Body, color = BastionColors.StatusWarn)
                        if (host.canTryTailscale(error)) TailscaleHelp()
                        Row {
                            if (host.macs.isNotEmpty()) TextButton(onClick = { onWakeHost(host) }) { Text("Wake") }
                            TextButton(onClick = { editing = true }) { Text("Check address") }
                        }
                        // Keep the selected host stable, even when another one answers first.
                        val available = hosts.filter { it.id in connectedIds }
                        if (available.isNotEmpty()) {
                            val other = available.singleOrNull()
                            TextButton(onClick = {
                                if (other == null) switcher = true else onSelectHost(other.id)
                            }) {
                                Text(if (other == null) "Switch host · " + available.size + " online"
                                    else "Switch to " + other.displayLabel(hosts) + " · Online",
                                    color = BastionColors.StatusOnline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                val clusterName = if (snap == null) host.clusterName else snap.proxmox?.name
                if (clusterName != null) key(host.id) {
                    ProxmoxClusterCard(clusterName, host.name, snap?.proxmox, online, busy) { onConnectHost(host) }
                }
                if (snap != null) {
                    val tools = snap.harnesses.filter {
                        if (it.kind == "http_api") BuildConfig.ENABLE_HTTP_HARNESS else snap.shells.isNotEmpty()
                    }
                    if (snap.shells.isNotEmpty() || tools.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            snap.shells.forEach { shell ->
                                BastionPill(shell.label, onClick = { onLaunchHostShell(host, shell.id, null, false) })
                            }
                            tools.forEach { tool ->
                                BastionPill(tool.label, onClick = {
                                    if (tool.kind == "http_api") onLaunchHttpHarness(host, tool)
                                    else snap.shells.firstOrNull()?.let { onLaunchHostShell(host, it.id, tool.id, true) }
                                })
                            }
                        }
                    }
                }
            }
            if (mode == ArtMode.SHOWCASE) {
                CrusaderCanvas(style = renderStyle, magicPulse = animate, paused = !animate || !allowMotion,
                    modifier = Modifier.fillMaxWidth().height(240.dp))
            }
        }
        val readings: @Composable ColumnScope.() -> Unit = {
            if (host != null) {
                if (snap != null) LiveReadings(snap, showSystem = false) else {
                    HorizontalDivider(color = BastionColors.Hairline)
                    val cached = host.cpuSummary != null || host.ramGb != null || host.knownGpus.isNotEmpty() ||
                        host.knownShells.isNotEmpty() || host.knownHarnesses.isNotEmpty() || host.knownRuntimes.isNotEmpty()
                    if (cached) Text("SAVED HARDWARE & TOOLS", style = BastionType.Overline)
                    else Text(if (online) "Reading hardware…" else "Hardware details will appear when the agent connects.",
                        style = BastionType.Body, color = BastionColors.Steel300)
                    host.cpuSummary?.let { Reading("Processor", it) }
                    host.ramGb?.let { Reading("Memory", "$it GiB installed") }
                    host.knownGpus.forEachIndexed { i, gpu -> Reading("GPU " + (i + 1), gpu) }
                    if (host.knownShells.isNotEmpty()) Reading("Shells", host.knownShells.joinToString(", "))
                    if (host.knownHarnesses.isNotEmpty()) Reading("Tools", host.knownHarnesses.joinToString(", "))
                    if (host.knownRuntimes.isNotEmpty()) Reading("Runtimes", host.knownRuntimes.joinToString(", "))
                }
            }
        }
        BoxWithConstraints(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
            val spacing = Arrangement.spacedBy(16.dp)
            if (host != null && maxWidth >= 650.dp && maxHeight < 500.dp) {
                Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(deckScroll).padding(vertical = 12.dp),
                        verticalArrangement = spacing, content = overview)
                    Column(Modifier.weight(1f).verticalScroll(key(host.id) { rememberScrollState() }).padding(vertical = 12.dp),
                        verticalArrangement = spacing, content = readings)
                }
            } else Column(Modifier.fillMaxWidth().verticalScroll(deckScroll).padding(20.dp), verticalArrangement = spacing) {
                overview()
                readings()
            }
        }
    }
    if (settings) AppearanceDialog(
        host, defaultMode, hostMode, renderStyle, animate, allowMotion, custom,
        onMode = { appearance.mode = it; defaultMode = it },
        onHostMode = { value -> host?.let { appearance.setHostMode(it.id, value); hostMode = value } },
        onStyle = onToggleStyle, onMotion = onToggleMotion,
        onMark = { id, value -> appearance.setMark(id, value); if (host?.id == id) custom = value },
        onClose = { settings = false }
    )
    if (editing && host != null) EditWorkstation(host, !online,
        onSave = { alias, address -> editing = false; onEditHost(host, alias, address) },
        dismiss = { editing = false })
    if (removing && host != null) GlassAlertDialog(onDismissRequest = { removing = false },
        title = { Text("Remove " + host.displayLabel(hosts) + "?") },
        text = { Text("This removes the pairing, saved desktop login and terminal tabs from this phone. Pair again to reconnect.") },
        confirmButton = { TextButton(onClick = { removing = false; onDeleteHost(host) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } })
}

@Composable
private fun DeckAction(
    modifier: Modifier, title: String, detail: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit
) {
    val foreground = if (enabled) BastionColors.Bone else BastionColors.Steel400
    Column(modifier
        .blackGlass(edge = if (enabled) GlassEdge.Active else GlassEdge.Disabled)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, null, Modifier.size(24.dp), tint = foreground)
        Spacer(Modifier.height(4.dp))
        Text(title, style = BastionType.Heading, color = foreground)
        Text(detail, style = BastionType.TermSm, color = BastionColors.Steel300,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EditWorkstation(
    host: SavedHost, offline: Boolean,
    onSave: (String?, String?) -> Unit, dismiss: () -> Unit
) {
    var name by remember { mutableStateOf(host.alias.orEmpty()) }
    var address by remember { mutableStateOf("") }
    val route = if (offline) address.asEndpoint() else null
    val invalid = offline && address.isNotBlank() && route == null
    GlassAlertDialog(dismiss, { Text("Edit workstation") }, {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(48) }, singleLine = true,
                label = { Text("Name on this phone") }, placeholder = { Text(host.name) })
            Text(host.primaryEndpoint() + " · port " + host.port, style = BastionType.TermSm)
            if (offline) {
                OutlinedTextField(address, { address = it.take(253) }, singleLine = true, isError = invalid,
                    label = { Text("New IP or hostname") })
                Text(if (invalid) "Use an IP address or hostname without a port."
                    else "If the address changed, enter the new one. Bastion saves it after verifying the computer.",
                    style = BastionType.Body)
            }
        }
    }, {
        TextButton(enabled = !invalid, onClick = { onSave(name.trim().takeIf { it.isNotEmpty() && it != host.name }, route) }) {
            Text(if (route == null) "Save" else "Save and retry")
        }
    }, { TextButton(onClick = dismiss) { Text("Cancel") } })
}

private fun gb(value: Float) = String.format(Locale.US, "%.1f", value)

@Composable
private fun Reading(label: String, value: String, usage: Float? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = BastionType.Label, color = BastionColors.Steel400)
        Text(value, style = BastionType.Term, color = BastionColors.Bone)
        if (usage != null && usage.isFinite() && usage >= 0f) {
            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp).background(BastionColors.Hairline)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(usage.coerceAtMost(1f)).background(BastionColors.Steel300))
            }
        }
    }
}

@Composable
fun LiveReadings(snap: HostSnapshotData, showSystem: Boolean = true) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color = BastionColors.Hairline)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("LIVE READINGS", style = BastionType.Overline, modifier = Modifier.weight(1f, fill = false))
            StatusBadge(snap.computedStatus())
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val spacing = Arrangement.spacedBy(14.dp)
            if (maxWidth >= 560.dp && snap.gpus.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = spacing) { GraphicsReadings(snap) }
                    Column(Modifier.weight(1f), verticalArrangement = spacing) { SystemReadings(snap, showSystem) }
                }
            } else Column(verticalArrangement = spacing) {
                GraphicsReadings(snap)
                SystemReadings(snap, showSystem)
            }
        }
    }
}

@Composable
private fun GraphicsReadings(snap: HostSnapshotData) {
    snap.gpus.forEachIndexed { i, gpu ->
        val hasMemory = gpu.vramTotalMb > 0 && gpu.vramUsedMb >= 0
        Reading("GPU " + (i + 1) + " · " + gpu.name, buildList {
            if (hasMemory) add("${gb(gpu.vramUsedMb / 1024f)} / ${gb(gpu.vramTotalMb / 1024f)} GiB VRAM")
            else if (gpu.vramTotalMb > 0) add("VRAM " + gb(gpu.vramTotalMb / 1024f) + " GiB total · usage unavailable")
            else add("VRAM unavailable")
            if (gpu.utilPct >= 0) add("${gpu.utilPct}% load")
            if (gpu.tempC > 0) add("${gpu.tempC} °C")
            if (gpu.powerW > 0) add("${gpu.powerW.toInt()} W")
        }.joinToString(" · "), if (hasMemory) gpu.vramUsedMb.toFloat() / gpu.vramTotalMb else null)
    }
}

@Composable
private fun SystemReadings(snap: HostSnapshotData, showSystem: Boolean) {
    Reading("Processor", "${snap.cpuModel} · ${snap.cpuPct.toInt()}%", snap.cpuPct / 100)
    Reading("Memory", "${gb(snap.ramUsedGb)} / ${gb(snap.ramTotalGb)} GiB", snap.ramUsedGb / snap.ramTotalGb)
    snap.disks.forEach { Reading("Storage · " + it.mount, "${it.usedGb} / ${it.totalGb} GiB · ${it.pct}% used", it.pct / 100f) }
    snap.ups?.let { Reading("UPS · " + it.status, "${it.chargePct}% · ${it.watts} W · ${it.runtimeMin} min") }
    if (showSystem) snap.reportedOs?.let { Reading("System", it.name ?: it.id.orEmpty()) }
}

@Composable
private fun AppearanceDialog(
    host: SavedHost?, mode: ArtMode, hostMode: ArtMode?, style: RenderStyle, animate: Boolean, motionEnabled: Boolean, custom: String?,
    onMode: (ArtMode) -> Unit, onHostMode: (ArtMode?) -> Unit, onStyle: () -> Unit, onMotion: () -> Unit,
    onMark: (String, String?) -> Unit, onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importHost by rememberSaveable { mutableStateOf<String?>(null) }
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = importHost
        if (uri != null && id != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { MarkImport.read(context, uri) } }
                .onSuccess { onMark(id, it); feedback = "Host mark saved." }
                .onFailure { feedback = it.localizedMessage ?: "Could not read file." }
        }
    }
    GlassAlertDialog(onDismissRequest = onClose, title = { Text("Appearance") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckMark(style, Modifier.fillMaxWidth().height(34.dp), wordmark = true)
            Text("Default artwork", style = BastionType.Label)
            ArtMode.entries.forEach { item ->
                FilterChip(selected = mode == item, onClick = { onMode(item) }, label = { Text(item.label) })
            }
            Text("Glyph style", style = BastionType.Label)
            RenderStyle.entries.forEach { item ->
                FilterChip(style == item, { if (style != item) onStyle() }, label = {
                    Text(if (item == RenderStyle.BRAILLE) "Unicode Braille" else "Hybrid Shaded ASCII")
                })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (!motionEnabled) "Static · system motion setting" else if (animate) "Rotate and pulse" else "Static",
                    modifier = Modifier.weight(1f), style = BastionType.Label)
                Switch(animate && motionEnabled, { onMotion() }, enabled = motionEnabled)
            }
            if (host != null) {
                HorizontalDivider(color = BastionColors.Hairline)
                var choosing by remember { mutableStateOf(false) }
                Text(host.name, style = BastionType.Heading)
                Box {
                    TextButton(onClick = { choosing = true }) { Text("Artwork · " + (hostMode?.label ?: "Use default")) }
                    DropdownMenu(choosing, { choosing = false }, border = glassBorder, shape = BastionShapes.RadiusSm) {
                        (listOf<ArtMode?>(null) + ArtMode.entries).forEach { choice ->
                            DropdownMenuItem({ Text(choice?.label ?: "Use default") }, { onHostMode(choice); choosing = false })
                        }
                    }
                }
                Text("Compact mark", style = BastionType.Label)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DeckMark(style, Modifier.size(40.dp), custom)
                    TextButton(onClick = { importHost = host.id; picker.launch(arrayOf("*/*")) }) { Text("Import .txt or .ans") }
                }
                if (custom != null) TextButton(onClick = { onMark(host.id, null); feedback = "Bastion mark restored." }) { Text("Use Bastion mark") }
                feedback?.let { Text(it, style = BastionType.Body) }
            }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Done") } })
}
