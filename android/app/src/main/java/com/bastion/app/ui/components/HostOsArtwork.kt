package com.bastion.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bastion.app.data.HostOsLogo
import com.bastion.app.data.HostSnapshotData
import com.bastion.app.data.SavedHost
import com.bastion.app.ui.theme.BastionColors
import com.bastion.app.ui.theme.BastionShapes
import com.bastion.app.ui.theme.BastionType
import java.util.Locale

// Same system colors as the Bastion 2.0 artwork.
internal fun systemInk(logo: HostOsLogo): Color =
    when (logo) {
        HostOsLogo.WINDOWS -> Color(0xFF4CC2FF)
        HostOsLogo.MACOS -> Color(0xFFC9CED6)
        HostOsLogo.ARCH, HostOsLogo.ARCHCRAFT, HostOsLogo.ARTIX -> Color(0xFF35A7E0)
        HostOsLogo.FEDORA, HostOsLogo.NOBARA -> Color(0xFF5FAEE6)
        HostOsLogo.UBUNTU, HostOsLogo.KUBUNTU -> Color(0xFFF07342)
        HostOsLogo.DEBIAN, HostOsLogo.RASPBIAN -> Color(0xFFE2557F)
        HostOsLogo.MINT, HostOsLogo.OPENSUSE, HostOsLogo.MANJARO, HostOsLogo.VOID -> Color(0xFF86C96B)
        HostOsLogo.NIXOS, HostOsLogo.ALPINE, HostOsLogo.KALI, HostOsLogo.ZORIN -> Color(0xFF7EBAE4)
        HostOsLogo.POP, HostOsLogo.CACHY -> Color(0xFF4CC4C8)
        HostOsLogo.RHEL, HostOsLogo.CENTOS -> Color(0xFFF0605C)
        HostOsLogo.ROCKY, HostOsLogo.ALMA -> Color(0xFF3CC79A)
        HostOsLogo.GENTOO, HostOsLogo.ENDEAVOUR, HostOsLogo.BAZZITE, HostOsLogo.GARUDA -> Color(0xFFA99BE8)
        HostOsLogo.LINUX -> Color(0xFFF2C744)
        HostOsLogo.DEEPIN, HostOsLogo.ELEMENTARY, HostOsLogo.MX, HostOsLogo.SLACKWARE,
        HostOsLogo.SOLUS, HostOsLogo.MAGEIA, HostOsLogo.STEAMOS -> Color(0xFF78BBEE)
        HostOsLogo.NEON, HostOsLogo.PARROT -> Color(0xFF53D4C7)
        HostOsLogo.DEVUAN, HostOsLogo.TAILS -> Color(0xFFB5A6F0)
        HostOsLogo.UNKNOWN -> BastionColors.Steel300
    }

@Composable
internal fun HostOsArtwork(logo: HostOsLogo, osLabel: String, host: SavedHost, snapshot: HostSnapshotData?,
    panelSize: Dp? = null) {
    val tint = panelSize?.let { systemInk(logo) }
    var expanded by rememberSaveable(host.id) { mutableStateOf(false) }
    Box(
        Modifier.size(width = panelSize ?: 100.dp, height = panelSize ?: 88.dp)
            .clip(BastionShapes.RadiusSm)
            .clickable(role = Role.Button, onClickLabel = "Enlarge artwork") { expanded = true },
        contentAlignment = Alignment.Center
    ) {
        if (panelSize == null) {
            OsMark(logo, false, Modifier.fillMaxSize().padding(start = 2.dp, top = 3.dp, end = 16.dp, bottom = 3.dp))
        } else {
            OsMark(logo, panelSize >= 90.dp, Modifier.fillMaxSize().padding(3.dp), tint)
        }
        Icon(
            Icons.Outlined.OpenInFull, contentDescription = null,
            modifier = Modifier.align(Alignment.BottomEnd).background(BastionColors.Void).size(if (panelSize == null) 14.dp else 10.dp),
            tint = BastionColors.Steel400
        )
    }
    if (expanded) {
        Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(16.dp)
                    .semantics { paneTitle = "Workstation details" },
                shape = BastionShapes.RadiusSm,
                color = BastionColors.Void,
                border = BorderStroke(1.dp, BastionColors.Hairline)
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(host.name, style = BastionType.Heading, modifier = Modifier.weight(1f))
                        IconButton(onClick = { expanded = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close artwork", tint = BastionColors.Bone)
                        }
                    }
                    HorizontalDivider(color = BastionColors.Hairline)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val wide = maxWidth >= 480.dp
                        val artSize = if (wide) (maxWidth * .44f).coerceAtMost(250.dp) else (maxWidth - 40.dp).coerceAtMost(270.dp)
                        val scroll = Modifier.verticalScroll(rememberScrollState()).padding(20.dp)
                        if (wide) {
                            Row(scroll, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                OsMark(logo, true, Modifier.size(artSize), tint)
                                SystemDetails(osLabel, host, snapshot, Modifier.weight(1f))
                            }
                        } else {
                            Column(scroll, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                OsMark(logo, true, Modifier.align(Alignment.CenterHorizontally).size(artSize), tint)
                                SystemDetails(osLabel, host, snapshot, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OsMark(logo: HostOsLogo, detail: Boolean, modifier: Modifier, tint: Color? = null) {
    val assets = LocalContext.current.assets
    val text = remember(assets, logo, detail) {
        assets.open(logo.assetPath(detail)).bufferedReader(Charsets.US_ASCII).use { it.readText() }
    }
    val description = if (logo == HostOsLogo.UNKNOWN) "Workstation ASCII icon" else "${logo.label} ASCII logo"
    GlyphMark(text, modifier, description, generatedLogo = true, tint = tint)
}

@Composable
private fun SystemDetails(osLabel: String, host: SavedHost, snapshot: HostSnapshotData?, modifier: Modifier) {
    val cpu = snapshot?.cpuModel?.takeIf { it.isNotBlank() } ?: host.cpuSummary
    val ram = snapshot?.ramTotalGb?.takeIf { it > 0f }?.let { String.format(Locale.US, "%.1f GiB", it) }
        ?: host.ramGb?.takeIf { it > 0 }?.let { "$it GiB" }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(osLabel, style = BastionType.Title, modifier = Modifier.semantics { heading() })
        if (!cpu.isNullOrBlank()) HardwareValue("Processor", cpu)
        if (ram != null) HardwareValue("Installed memory", ram)
    }
}

@Composable
private fun HardwareValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = BastionType.Label, color = BastionColors.Steel400)
        Text(value, style = BastionType.Term)
    }
}
