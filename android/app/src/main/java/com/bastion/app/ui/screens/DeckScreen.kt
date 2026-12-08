package com.bastion.app.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.bastion.app.data.*
import com.bastion.app.ui.components.CrusaderCanvas
import com.bastion.app.ui.theme.*
import java.util.Locale

@Composable
fun DeckScreen(
    hosts: List<SavedHost>,
    selectedHostId: String?, // null = local phone
    snapshots: Map<String, HostSnapshotData>,
    activeEndpoints: Map<String, String>,
    connectingHostIds: Set<String>,
    hostErrors: Map<String, String>,
    activeCharacter: CharacterEntry,
    renderStyle: RenderStyle,
    magicPulse: Boolean,
    activeTabCount: Int,
    phoneMemSummary: String,
    phoneStorageSummary: String,
    onSelectHost: (String?) -> Unit,
    onToggleStyle: () -> Unit,
    onTogglePulse: () -> Unit,
    onOpenCharacters: () -> Unit,
    onOpenPair: () -> Unit,
    onOpenTerminalTab: () -> Unit,
    onLaunchLocalShell: () -> Unit,
    onConnectHost: (SavedHost) -> Unit,
    onLaunchHostShell: (SavedHost, String, String?, Boolean) -> Unit,
    onLaunchHttpHarness: (SavedHost, HarnessOption) -> Unit,
    onWakeHost: (SavedHost) -> Unit,
    onDeleteHost: (SavedHost) -> Unit
) {
    var paused by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // --- Top Bar: Official Brand Kit Lockup + Mode Controls ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BastionLockup()
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BastionPill(
                    label = if (renderStyle == RenderStyle.BRAILLE) "Braille" else "Hybrid",
                    selected = true,
                    onClick = onToggleStyle
                )
                BastionPill(
                    label = if (magicPulse) "Pulse" else "Static",
                    selected = magicPulse,
                    onClick = onTogglePulse
                )
                if (activeTabCount > 0) {
                    BastionPill(
                        label = "Terminal",
                        selected = false,
                        onClick = onOpenTerminalTab
                    )
                }
            }
        }

        // --- Host Selector Strip ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BastionPill(
                label = "Phone",
                selected = selectedHostId == null,
                onClick = { onSelectHost(null) }
            )
            hosts.forEach { host ->
                BastionPill(
                    label = host.name,
                    selected = selectedHostId == host.id,
                    onClick = { onSelectHost(host.id) }
                )
            }
            BastionPill(
                label = "+ Add host",
                selected = false,
                onClick = onOpenPair
            )
            BastionPill(
                label = "Roster",
                selected = false,
                onClick = onOpenCharacters
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // --- Foldable-Adaptive Main Workspace ---
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            val isWide = maxWidth >= 620.dp
            val selectedHost = hosts.find { it.id == selectedHostId }
            val snapshot = selectedHost?.let { snapshots[it.id] }
            val endpoint = selectedHost?.let { activeEndpoints[it.id] }
            val isConnecting = selectedHost != null && connectingHostIds.contains(selectedHost.id)
            val errMsg = selectedHost?.let { hostErrors[it.id] }

            if (isWide) {
                // Unfolded Samsung Z Fold inner screen: side-by-side 46% Crusader / 54% Command Deck
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(0.46f)
                            .fillMaxHeight()
                            .clickable { paused = !paused }
                    ) {
                        CrusaderCanvas(
                            character = activeCharacter,
                            style = renderStyle,
                            magicPulse = magicPulse,
                            paused = paused
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DeckDetailsPanel(
                            selectedHost = selectedHost,
                            snapshot = snapshot,
                            endpoint = endpoint,
                            isConnecting = isConnecting,
                            errorMsg = errMsg,
                            hostsCount = hosts.size,
                            onlineCount = snapshots.size,
                            phoneMemSummary = phoneMemSummary,
                            phoneStorageSummary = phoneStorageSummary,
                            onLaunchLocalShell = onLaunchLocalShell,
                            onConnectHost = onConnectHost,
                            onLaunchHostShell = onLaunchHostShell,
                            onLaunchHttpHarness = onLaunchHttpHarness,
                            onWakeHost = onWakeHost,
                            onDeleteHost = onDeleteHost,
                            onOpenPair = onOpenPair
                        )
                    }
                }
            } else {
                // Portrait / Fold cover screen: full-width Crusader hero stacked over Obsidian Deck
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(330.dp)
                            .clickable { paused = !paused }
                    ) {
                        CrusaderCanvas(
                            character = activeCharacter,
                            style = renderStyle,
                            magicPulse = magicPulse,
                            paused = paused
                        )
                    }

                    DeckDetailsPanel(
                        selectedHost = selectedHost,
                        snapshot = snapshot,
                        endpoint = endpoint,
                        isConnecting = isConnecting,
                        errorMsg = errMsg,
                        hostsCount = hosts.size,
                        onlineCount = snapshots.size,
                        phoneMemSummary = phoneMemSummary,
                        phoneStorageSummary = phoneStorageSummary,
                        onLaunchLocalShell = onLaunchLocalShell,
                        onConnectHost = onConnectHost,
                        onLaunchHostShell = onLaunchHostShell,
                        onLaunchHttpHarness = onLaunchHttpHarness,
                        onWakeHost = onWakeHost,
                        onDeleteHost = onDeleteHost,
                        onOpenPair = onOpenPair
                    )
                }
            }
        }
    }
}

@Composable
private fun DeckDetailsPanel(
    selectedHost: SavedHost?,
    snapshot: HostSnapshotData?,
    endpoint: String?,
    isConnecting: Boolean,
    errorMsg: String?,
    hostsCount: Int,
    onlineCount: Int,
    phoneMemSummary: String,
    phoneStorageSummary: String,
    onLaunchLocalShell: () -> Unit,
    onConnectHost: (SavedHost) -> Unit,
    onLaunchHostShell: (SavedHost, String, String?, Boolean) -> Unit,
    onLaunchHttpHarness: (SavedHost, HarnessOption) -> Unit,
    onWakeHost: (SavedHost) -> Unit,
    onDeleteHost: (SavedHost) -> Unit,
    onOpenPair: () -> Unit
) {
    if (selectedHost == null) {
        // --- Phone Local Deck Card ---
        BastionCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(text = "DEVICE", style = BastionType.Overline)
                    Text(text = Build.MODEL, style = BastionType.Heading)
                }
                StatusBadge(status = HostStatus.ONLINE)
            }
            Spacer(modifier = Modifier.height(10.dp))
            TelemetryRow("OS", "Android ${Build.VERSION.RELEASE} (${Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64"})")
            TelemetryRow("Memory", phoneMemSummary)
            TelemetryRow("Storage", phoneStorageSummary)
            TelemetryRow("Fleet", "$onlineCount / $hostsCount paired online")

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BastionPill(
                    label = "Local shell",
                    selected = true,
                    onClick = onLaunchLocalShell
                )
                BastionPill(
                    label = "Pair host",
                    selected = false,
                    onClick = onOpenPair
                )
            }
        }

        if (hostsCount == 0) {
            BastionCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = "HOSTS", style = BastionType.Overline)
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "No hosts.", style = BastionType.Heading)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Run bastion-agent serve --pair on a workstation or add an SSH host.",
                    style = BastionType.TermSm
                )
            }
        }
        return
    }

    // --- Selected Remote Host Card ---
    val status = when {
        snapshot != null -> snapshot.computedStatus()
        selectedHost.kind == HostKind.SSH -> HostStatus.ONLINE
        else -> HostStatus.OFFLINE
    }

    BastionCard(modifier = Modifier.fillMaxWidth(), selected = snapshot != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (selectedHost.kind == HostKind.AGENT) "BASTION AGENT" else "SSH HOST",
                    style = BastionType.Overline
                )
                Text(text = selectedHost.name, style = BastionType.Title)
            }
            StatusBadge(status = status)
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${endpoint ?: selectedHost.primaryEndpoint()} · port ${selectedHost.port}",
            style = BastionType.TermSm
        )

        if (!errorMsg.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = errorMsg,
                style = BastionType.TermSm,
                color = BastionColors.StatusCritical
            )
        }

        if (snapshot != null) {
            Spacer(modifier = Modifier.height(12.dp))
            // Primary Readouts Row (CPU + RAM)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MetricBox(
                    overline = "CPU",
                    readout = String.format(Locale.US, "%.0f%%", snapshot.cpuPct),
                    unit = "${snapshot.cpuThreads}T",
                    modifier = Modifier.weight(1f)
                )
                MetricBox(
                    overline = "MEMORY",
                    readout = String.format(Locale.US, "%.1f", snapshot.ramUsedGb),
                    unit = "/ ${String.format(Locale.US, "%.0f", snapshot.ramTotalGb)} GB",
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            TelemetryRow("OS", snapshot.osName)
            if (snapshot.cpuModel.isNotBlank()) {
                TelemetryRow("Processor", snapshot.cpuModel)
            }
            snapshot.gpus.forEachIndexed { i, gpu ->
                val vram = String.format(Locale.US, "%.1f/%.0f GB", gpu.vramUsedMb / 1024f, gpu.vramTotalMb / 1024f)
                TelemetryRow(
                    "GPU ${i + 1}",
                    "${gpu.name} · ${gpu.utilPct}% · ${gpu.tempC} °C · $vram · ${gpu.powerW.toInt()} W"
                )
            }
            if (snapshot.disks.isNotEmpty()) {
                val diskStr = snapshot.disks.joinToString(" · ") { "${it.mount} ${it.pct}%" }
                TelemetryRow("Disks", diskStr)
            }
            snapshot.ups?.let { ups ->
                TelemetryRow("UPS", "${ups.status} · ${ups.chargePct}% · ${ups.watts} W · ${ups.runtimeMin} min")
            }
            TelemetryRow("Uptime", formatUptime(snapshot.uptimeSecs))

            // --- Shells Launcher Row ---
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = "SHELLS", style = BastionType.Overline)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                snapshot.shells.forEach { sh ->
                    BastionPill(
                        label = sh.label,
                        selected = sh.id == "powershell" || sh.id == "pwsh" || sh.id == "zsh" || sh.id == "bash",
                        onClick = { onLaunchHostShell(selectedHost, sh.id, null, false) }
                    )
                }
            }

            // --- Clean Utilitarian Host Harnesses Strip ---
            Spacer(modifier = Modifier.height(12.dp))
            val harnessNames = snapshot.harnesses.joinToString(" · ") { it.label }
            Text(
                text = if (harnessNames.isBlank()) "Harnesses: none" else "Harnesses: $harnessNames",
                style = BastionType.TermSm,
                color = BastionColors.Steel300
            )
            if (snapshot.harnesses.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    snapshot.harnesses.forEach { h ->
                        BastionPill(
                            label = h.label,
                            selected = false,
                            onClick = {
                                if (h.kind == "http_api") {
                                    onLaunchHttpHarness(selectedHost, h)
                                } else {
                                    val defaultShell = snapshot.shells.firstOrNull()?.id ?: "powershell"
                                    onLaunchHostShell(selectedHost, defaultShell, h.id, true)
                                }
                            }
                        )
                    }
                }
            }
        } else {
            // Show hardware, GPUs, shells, and local AI/harnesses decoded from QR even while offline/asleep
            val hasQrMeta = !selectedHost.cpuSummary.isNullOrBlank() ||
                selectedHost.knownGpus.isNotEmpty() ||
                selectedHost.knownHarnesses.isNotEmpty()
            if (hasQrMeta) {
                Spacer(modifier = Modifier.height(10.dp))
                selectedHost.cpuSummary?.let { cpu ->
                    val ramPart = selectedHost.ramGb?.let { " · $it GB" } ?: ""
                    TelemetryRow("Hardware", "$cpu$ramPart")
                }
                if (selectedHost.knownGpus.isNotEmpty()) {
                    TelemetryRow("GPUs", selectedHost.knownGpus.joinToString(" · "))
                }
                if (selectedHost.knownShells.isNotEmpty()) {
                    TelemetryRow("Shells", selectedHost.knownShells.joinToString(" · "))
                }
                if (selectedHost.knownHarnesses.isNotEmpty()) {
                    TelemetryRow("Local AI", selectedHost.knownHarnesses.joinToString(" · "))
                }
                if (selectedHost.knownRuntimes.isNotEmpty()) {
                    TelemetryRow("Runtimes", selectedHost.knownRuntimes.joinToString(" · "))
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedHost.kind == HostKind.AGENT) {
                    BastionPill(
                        label = if (isConnecting) "Connecting..." else "Connect",
                        selected = true,
                        onClick = { if (!isConnecting) onConnectHost(selectedHost) }
                    )
                } else {
                    BastionPill(
                        label = "Open SSH",
                        selected = true,
                        onClick = { onLaunchHostShell(selectedHost, "ssh", null, false) }
                    )
                }
                if (selectedHost.macs.isNotEmpty()) {
                    BastionPill(
                        label = "Wake",
                        selected = false,
                        onClick = { onWakeHost(selectedHost) }
                    )
                }
                BastionPill(
                    label = "Remove",
                    destructive = true,
                    onClick = { onDeleteHost(selectedHost) }
                )
            }
        }

        if (snapshot != null && selectedHost.macs.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BastionPill(
                    label = "Wake",
                    selected = false,
                    onClick = { onWakeHost(selectedHost) }
                )
                BastionPill(
                    label = "Remove",
                    destructive = true,
                    onClick = { onDeleteHost(selectedHost) }
                )
            }
        }
    }
}

@Composable
private fun MetricBox(
    overline: String,
    readout: String,
    unit: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(BastionShapes.RadiusSm)
            .background(BastionColors.Obsidian200)
            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusSm)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(text = overline, style = BastionType.Overline)
        Spacer(modifier = Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = readout, style = BastionType.Readout)
            Text(
                text = unit,
                style = BastionType.TermSm,
                modifier = Modifier.padding(bottom = 3.dp)
            )
        }
    }
}

@Composable
private fun TelemetryRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = BastionType.TermSm,
            color = BastionColors.Steel400,
            modifier = Modifier.width(78.dp)
        )
        Text(
            text = value,
            style = BastionType.TermSm,
            color = BastionColors.Bone,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun formatUptime(secs: Long): String {
    val d = secs / 86400
    val h = (secs % 86400) / 3600
    val m = (secs % 3600) / 60
    return when {
        d > 0 -> "${d} d ${h} h"
        h > 0 -> "${h} h ${m} m"
        else -> "${m} m"
    }
}
