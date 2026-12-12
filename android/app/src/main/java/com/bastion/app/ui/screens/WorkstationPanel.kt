package com.bastion.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bastion.app.data.*
import com.bastion.app.ui.components.HostOsArtwork
import com.bastion.app.ui.components.systemInk
import com.bastion.app.ui.theme.*

@Composable
internal fun WorkstationPanel(host: SavedHost?, snap: HostSnapshotData?, showArt: Boolean) {
    val identity = snap?.reportedOs ?: host?.reportedOs
    val logo = HostOsLogo.forHost(identity?.id, identity?.name, host?.os)
    val os = identity?.name ?: logo.label
    BoxWithConstraints(Modifier.width(228.dp).fillMaxHeight().background(BastionColors.Obsidian100)) {
        val compact = maxHeight < 410.dp
        val name = snap?.hostName?.ifBlank { null } ?: host?.name ?: "Workstation"
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (host != null && showArt) {
                val label: @Composable () -> Unit = {
                    Text(name, style = BastionType.Heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(os, style = BastionType.TermSm, color = systemInk(logo),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (compact) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HostOsArtwork(logo, os, host, snap, 66.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { label() }
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HostOsArtwork(logo, os, host, snap, 128.dp)
                        label()
                    }
                }
            } else Text(name, style = BastionType.Title)
            if (snap != null) LiveReadings(snap, showSystem = !showArt || host == null)
            else Text("Telemetry disconnected", style = BastionType.Term, color = BastionColors.StatusWarn)
        }
    }
}
