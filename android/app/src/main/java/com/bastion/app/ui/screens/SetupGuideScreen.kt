package com.bastion.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.bastion.app.ui.theme.*

private const val HOST_DOWNLOADS = "https://github.com/djcapps/Bastion/releases"
private const val TAILSCALE_ANDROID = "https://play.google.com/store/apps/details?id=com.tailscale.ipn"

@Composable
internal fun SetupGuideScreen(firstLaunch: Boolean, onClose: () -> Unit, onPair: () -> Unit) {
    val context = LocalContext.current
    var fallbackUrl by remember { mutableStateOf<String?>(null) }

    fun launch(intent: Intent, url: String) {
        fallbackUrl = try {
            context.startActivity(intent)
            null
        } catch (_: ActivityNotFoundException) {
            url
        } catch (_: SecurityException) {
            url
        }
    }

    Box(
        Modifier.fillMaxSize().background(BastionColors.Void).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BastionLockup(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(if (firstLaunch) "Skip for now" else "Close") }
            }
            Text("Connect a workstation", style = BastionType.Display, modifier = Modifier.semantics { heading() })
            BastionCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Text("Get the host agent", style = BastionType.Title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(6.dp))
                Text(
                    "On the computer you want to control, download the Bastion agent for your operating system from GitHub. Open it to display your pairing QR code.",
                    style = BastionType.Body
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { launch(Intent(Intent.ACTION_VIEW, HOST_DOWNLOADS.toUri()), HOST_DOWNLOADS) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = BastionShapes.RadiusSm
                    ) { Text("Host downloads on GitHub") }
                    IconButton(onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, HOST_DOWNLOADS)
                        }
                        launch(Intent.createChooser(share, "Share host downloads"), HOST_DOWNLOADS)
                    }) {
                        Icon(
                            Icons.Outlined.Share,
                            contentDescription = "Share host download link",
                            tint = BastionColors.Bone
                        )
                    }
                }
                if (fallbackUrl == HOST_DOWNLOADS) LinkFallback(HOST_DOWNLOADS)
            }
            BastionCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Text("Choose a network", style = BastionType.Title, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(6.dp))
                Text("On the same local network, you can pair right away.", style = BastionType.Body)
                Spacer(Modifier.height(8.dp))
                Text(
                    "For access away from home, you can install Tailscale on both devices. Connect them to the same Tailscale network, then generate a fresh QR code on the computer.",
                    style = BastionType.Body
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { launch(Intent(Intent.ACTION_VIEW, TAILSCALE_ANDROID.toUri()), TAILSCALE_ANDROID) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = BastionShapes.RadiusSm
                ) { Text("Get Tailscale on Google Play") }
                if (fallbackUrl == TAILSCALE_ANDROID) LinkFallback(TAILSCALE_ANDROID)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Scan the computer’s QR code or paste its pairing link.", style = BastionType.Body)
                Button(
                    onClick = onPair,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = BastionShapes.RadiusSm
                ) { Text("Pair workstation") }
            }
        }
    }
}

@Composable
private fun LinkFallback(url: String) {
    Spacer(Modifier.height(8.dp))
    SelectionContainer {
        Text(
            "You can copy this address and open it in a browser.\n$url",
            style = BastionType.Body,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}
