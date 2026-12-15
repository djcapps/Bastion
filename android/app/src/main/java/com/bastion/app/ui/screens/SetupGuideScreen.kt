package com.bastion.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import com.bastion.app.R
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

private const val HOST_DOWNLOADS = "https://djcapps.github.io/Bastion/#download"
private const val TAILSCALE_PACKAGE = "com.tailscale.ipn"
private const val TAILSCALE_ANDROID = "https://play.google.com/store/apps/details?id=$TAILSCALE_PACKAGE"

// Listen only while a connection error is visible. Opening the VPN app is an
// explicit user action. Never send it a computer address, code or credentials.
@Composable
internal fun TailscaleHelp() {
    val context = LocalContext.current
    val inactive by produceState(false, context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                value = !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            override fun onLost(network: Network) { value = false }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitDispose { manager.unregisterNetworkCallback(callback) }
    }
    if (!inactive) return
    var missing by remember { mutableStateOf(false) }
    var fallback by remember { mutableStateOf(false) }
    Text("No VPN is active. Connect Tailscale to try this computer’s private address.",
        style = BastionType.TermSm, color = BastionColors.Steel300)
    TextButton(onClick = {
        val intent = if (missing) Intent(Intent.ACTION_VIEW, TAILSCALE_ANDROID.toUri())
            else Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(TAILSCALE_PACKAGE)
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            if (missing) fallback = true else missing = true
        } catch (_: SecurityException) {
            fallback = true
        }
    }) { Text(if (missing) "Get Tailscale" else "Open Tailscale") }
    if (fallback) LinkFallback(TAILSCALE_ANDROID)
}

@Composable
internal fun SetupGuideScreen(firstLaunch: Boolean, onClose: () -> Unit, onPair: (scan: Boolean) -> Unit) {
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

    BoxWithConstraints(Modifier.fillMaxSize().background(BastionColors.Void).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 690.dp
        val art = maxHeight > 550.dp || wide
        val intro: @Composable ColumnScope.() -> Unit = {
            if (art) DeviceMark()
            Text("Connect your computer", style = BastionType.Display, modifier = Modifier.semantics { heading() })
            Text("Open Bastion Agent on your computer. Scan once to save the machine. Bastion reconnects when it’s available.",
                style = BastionType.Body)
            Text("Camera images stay on this phone. Pairing sends your phone model and public key to the computer.",
                style = BastionType.TermSm)
            ScanAction { onPair(true) }
            OutlinedButton(onClick = { onPair(false) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = BastionShapes.RadiusSm, border = glassBorder) { Text("Use a link or QR image") }
        }
        val help: @Composable ColumnScope.() -> Unit = {
            Text("FIRST TIME ON THIS COMPUTER?", style = BastionType.Overline)
            BastionCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Computer, null, Modifier.size(19.dp))
                    Text("Get Bastion Agent", style = BastionType.Heading)
                }
                Spacer(Modifier.height(6.dp))
                Text("On the computer, visit djcapps.github.io/Bastion and run the agent. Choose New code if needed. Enable Run at login to stay available after a restart.", style = BastionType.Body)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { launch(Intent(Intent.ACTION_VIEW, HOST_DOWNLOADS.toUri()), HOST_DOWNLOADS) }) {
                        Text("Open downloads")
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, HOST_DOWNLOADS)
                        }
                        launch(Intent.createChooser(share, "Share host downloads"), HOST_DOWNLOADS)
                    }) { Icon(Icons.Outlined.Share, "Share setup page", Modifier.size(19.dp)) }
                }
                if (fallbackUrl == HOST_DOWNLOADS) LinkFallback(HOST_DOWNLOADS)
                HorizontalDivider(color = BastionColors.Hairline)
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Wifi, null, Modifier.size(19.dp))
                    Text("Use the same Wi-Fi or VPN", style = BastionType.Heading)
                }
                Spacer(Modifier.height(6.dp))
                Text("Away from home? Use a private VPN such as Tailscale on both devices.", style = BastionType.Body)
                TextButton(onClick = { launch(Intent(Intent.ACTION_VIEW, TAILSCALE_ANDROID.toUri()), TAILSCALE_ANDROID) }) {
                    Text("Get Tailscale")
                }
                if (fallbackUrl == TAILSCALE_ANDROID) LinkFallback(TAILSCALE_ANDROID)
            }
            Text("Remote desktop needs an existing RDP service and your computer login. You can open a shell with the agent alone.",
                style = BastionType.TermSm)
        }
        Column(Modifier.widthIn(max = if (wide) 940.dp else 480.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BastionLockup(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(if (firstLaunch) "Skip for now" else "Close") }
            }
            HorizontalDivider(color = BastionColors.Hairline)
            if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(38.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp), content = intro)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp), content = help)
            } else {
                intro()
                Spacer(Modifier.height(2.dp))
                help()
            }
        }
    }
}

@Composable
internal fun ScanAction(onScan: () -> Unit) {
    Button(onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        shape = RoundedCornerShape(7.dp)) {
        Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(21.dp))
        Spacer(Modifier.width(10.dp))
        Text("Scan QR code", style = BastionType.Heading, color = BastionColors.Void)
    }
}

@Composable
private fun DeviceMark() {
    Box(Modifier.size(106.dp, 66.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.width / 106
            val edge = Stroke(1.4f * d)
            val silver = BastionColors.Steel400
            drawRoundRect(silver, Offset(d, 5*d), Size(82*d, 49*d), CornerRadius(4*d), edge)
            drawLine(silver, Offset(42*d, 55*d), Offset(42*d, 62*d), 1.5f*d)
            drawLine(silver, Offset(27*d, 62*d), Offset(57*d, 62*d), 1.5f*d)
            drawRoundRect(BastionColors.Void, Offset(69*d, 15*d), Size(32*d, 51*d), CornerRadius(5*d))
            drawRoundRect(BastionColors.Bone, Offset(73*d, 18*d), Size(24*d, 45*d), CornerRadius(4*d), edge)
            drawLine(silver, Offset(81*d, 59*d), Offset(89*d, 59*d), 1.5f*d)
            drawCircle(BastionColors.StatusOnline, 2.6f*d, Offset(85*d, 40*d))
        }
        Image(painterResource(R.drawable.ic_bastion_mark), null, Modifier.offset(31.dp, 18.dp).size(22.dp))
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
