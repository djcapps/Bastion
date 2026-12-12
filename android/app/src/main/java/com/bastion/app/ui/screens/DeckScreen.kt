package com.bastion.app.ui.screens

import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    onLaunchHostShell: (SavedHost, String, String?, Boolean) -> Unit,
    onLaunchHttpHarness: (SavedHost, HarnessOption) -> Unit,
    onWakeHost: (SavedHost) -> Unit,
    onDeleteHost: (SavedHost) -> Unit
) {
    val host = hosts.find { it.id == selectedHostId } ?: hosts.firstOrNull()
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
    var removing by remember(host?.id) { mutableStateOf(false) }
    var defaultMode by remember { mutableStateOf(appearance.mode) }
    var hostMode by remember(host?.id) { mutableStateOf(host?.let { appearance.hostMode(it.id) }) }
    val mode = hostMode ?: defaultMode
    var custom by remember(host?.id) { mutableStateOf(host?.let { appearance.mark(it.id) }) }
    val allowMotion = systemMotionEnabled()
    val deckScroll = key(host?.id) { rememberScrollState() }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    Column(Modifier.fillMaxSize().background(BastionColors.Void).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (activeTabCount > 0 && hosts.size > 1) "Deck" else "Workstations",
                style = BastionType.Heading, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (activeTabCount > 0) {
                TextButton(onClick = onOpenTerminalTab) { Text("Tabs ($activeTabCount)", style = BastionType.Term) }
            }
            if (hosts.size > 1) Box {
                TextButton(onClick = { switcher = true }) { Text("Switch host") }
                DropdownMenu(switcher, { switcher = false }) {
                    hosts.forEach { item -> DropdownMenuItem(
                        text = { Text(item.name) }, onClick = { switcher = false; onSelectHost(item.id) }
                    ) }
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Deck options", tint = BastionColors.Bone) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Appearance") }, { menu = false; settings = true })
                    DropdownMenuItem({ Text("Setup guide") }, { menu = false; onOpenSetupGuide() })
                    if (host != null) {
                        DropdownMenuItem({ Text("Pair workstation") }, { menu = false; onOpenPair() })
                        DropdownMenuItem({ Text("Local console") }, { menu = false; onLaunchLocalShell() })
                        if (host.macs.isNotEmpty()) DropdownMenuItem({ Text("Wake workstation") }, { menu = false; onWakeHost(host) })
                        DropdownMenuItem({ Text("Remove workstation") }, { menu = false; removing = true })
                    }
                    if (activeTabCount > 0) DropdownMenuItem({ Text("Terminal tabs ($activeTabCount)") }, { menu = false; onOpenTerminalTab() })
                    DropdownMenuItem({ Text("Privacy policy") }, {
                        menu = false
                        try {
                            uriHandler.openUri("https://github.com/djcapps/Bastion/blob/main/play-store/PRIVACY_POLICY.md")
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, "Open the Bastion repository on GitHub to read the privacy policy.", Toast.LENGTH_LONG).show()
                        }
                    })
                }
            }
        }
        HorizontalDivider(color = BastionColors.Hairline)
        Column(Modifier.fillMaxWidth().verticalScroll(deckScroll).padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (host == null) {
                if (mode == ArtMode.COMPACT) DeckMark(renderStyle, Modifier.size(54.dp))
                Text("Pair your workstation", style = BastionType.Display)
                Text("Scan the pairing code from bastion-agent to see hardware readings and open a shell.", style = BastionType.Body)
                Button(onClick = onOpenPair, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = BastionShapes.RadiusSm) {
                    Text("Pair workstation")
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
                            Text(host.name, style = BastionType.Display, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text(osLabel, style = BastionType.Term, color = BastionColors.Steel300)
                        Text(when {
                            online -> "Connected · verified agent"
                            busy -> "Connecting…"
                            else -> appearance.lastSeen(host.id).takeIf { it > 0 }?.let {
                                "Last seen " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                            } ?: "Disconnected"
                        }, style = BastionType.TermSm, color = if (online) BastionColors.StatusOnline else BastionColors.Steel300)
                    }
                    if (mode != ArtMode.OFF) {
                        HostOsArtwork(logo, osLabel, host, snap)
                    }
                }
                if (!error.isNullOrBlank()) Text(error, style = BastionType.Body, color = BastionColors.StatusCritical)
                val disk = snap?.disks?.maxByOrNull { it.pct }
                if (disk != null) {
                    Text("Storage · " + disk.mount, style = BastionType.Label)
                    Text("${disk.totalGb - disk.usedGb} GiB free", style = BastionType.Readout)
                } else if (snap != null) {
                    Text("Memory · " + gb(snap.ramUsedGb) + " / " + gb(snap.ramTotalGb) + " GiB", style = BastionType.Heading)
                } else host.cpuSummary?.let { Text(it, style = BastionType.Term) }
                val primary = when {
                    online && resumeAvailable -> "Resume session"
                    online -> "Open shell"
                    busy -> "Connecting…"
                    else -> "Reconnect"
                }
                Button(onClick = {
                    when {
                        !online -> onConnectHost(host)
                        resumeAvailable -> onResume()
                        else -> snap?.shells?.firstOrNull()?.let { onLaunchHostShell(host, it.id, null, false) }
                    }
                }, enabled = (!busy && !online) || (online && (resumeAvailable || !snap?.shells.isNullOrEmpty())),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = BastionShapes.RadiusSm) { Text(primary) }
                val clusterName = if (snap == null) host.clusterName else snap.proxmox?.name
                if (clusterName != null) key(host.id) {
                    ProxmoxClusterCard(clusterName, host.name, snap?.proxmox, online, busy) { onConnectHost(host) }
                }
                if (snap != null) {
                    if (snap.shells.isNotEmpty() || snap.harnesses.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            snap.shells.forEach { shell ->
                                BastionPill(shell.label, onClick = { onLaunchHostShell(host, shell.id, null, false) })
                            }
                            snap.harnesses.forEach { tool ->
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
            if (host != null) {
                if (snap != null) LiveReadings(snap) else {
                    HorizontalDivider(color = BastionColors.Hairline)
                    Text("PAIRING INVENTORY · CACHED", style = BastionType.Overline)
                    host.cpuSummary?.let { Reading("Processor", it) }
                    host.ramGb?.let { Reading("Memory", "$it GiB installed") }
                    host.knownGpus.forEachIndexed { i, gpu -> Reading("GPU " + (i + 1), gpu) }
                    if (host.knownShells.isNotEmpty()) Reading("Shells", host.knownShells.joinToString(", "))
                    if (host.knownHarnesses.isNotEmpty()) Reading("Tools", host.knownHarnesses.joinToString(", "))
                    if (host.knownRuntimes.isNotEmpty()) Reading("Runtimes", host.knownRuntimes.joinToString(", "))
                }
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
    if (removing && host != null) AlertDialog(onDismissRequest = { removing = false },
        title = { Text("Remove " + host.name + "?") }, text = { Text("Pair this workstation again to reconnect.") },
        confirmButton = { TextButton(onClick = { removing = false; onDeleteHost(host) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } })
}

private fun gb(value: Float) = String.format(Locale.US, "%.1f", value)

@Composable
private fun Reading(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = BastionType.Label, color = BastionColors.Steel400)
        Text(value, style = BastionType.Term, color = BastionColors.Bone)
    }
}

@Composable
fun LiveReadings(snap: HostSnapshotData, showSystem: Boolean = true) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color = BastionColors.Hairline)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("LIVE READINGS", style = BastionType.Overline)
            StatusBadge(snap.computedStatus())
        }
        snap.gpus.forEachIndexed { i, gpu ->
            Reading("GPU " + (i + 1) + " · " + gpu.name, buildList {
                if (gpu.vramTotalMb > 0 && gpu.vramUsedMb >= 0) add("${gb(gpu.vramUsedMb / 1024f)} / ${gb(gpu.vramTotalMb / 1024f)} GiB VRAM")
                else if (gpu.vramTotalMb > 0) add("VRAM " + gb(gpu.vramTotalMb / 1024f) + " GiB total · usage unavailable")
                else add("VRAM unavailable")
                if (gpu.utilPct > 0 || (gpu.utilPct == 0 && (gpu.vramTotalMb > 0 || gpu.tempC > 0))) add("${gpu.utilPct}% load")
                if (gpu.tempC > 0) add("${gpu.tempC} °C")
                if (gpu.powerW > 0) add("${gpu.powerW.toInt()} W")
            }.joinToString(" · ").ifBlank { "Sensor readings unavailable" })
        }
        Reading("Processor", "${snap.cpuModel} · ${snap.cpuPct.toInt()}%")
        Reading("Memory", "${gb(snap.ramUsedGb)} / ${gb(snap.ramTotalGb)} GiB")
        snap.disks.forEach { Reading("Storage · " + it.mount, "${it.usedGb} / ${it.totalGb} GiB · ${it.pct}% used") }
        snap.ups?.let { Reading("UPS · " + it.status, "${it.chargePct}% · ${it.watts} W · ${it.runtimeMin} min") }
        if (showSystem) snap.reportedOs?.let { Reading("System", it.name ?: it.id.orEmpty()) }
    }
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
    AlertDialog(onDismissRequest = onClose, title = { Text("Appearance") }, text = {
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
                    DropdownMenu(choosing, { choosing = false }) {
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
