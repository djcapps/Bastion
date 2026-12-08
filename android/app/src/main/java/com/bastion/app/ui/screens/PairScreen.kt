package com.bastion.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bastion.app.data.HostKind
import com.bastion.app.data.SavedHost
import com.bastion.app.ui.theme.*
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.UUID
import java.util.concurrent.Executors

@Composable
fun PairScreen(
    busy: Boolean,
    errorMsg: String?,
    onPairUri: (String) -> Unit,
    onAddSshHost: (SavedHost) -> Unit,
    onClose: () -> Unit
) {
    var mode by remember { mutableStateOf("agent") } // "agent" or "ssh"
    var uriText by remember { mutableStateOf("") }
    var scannerOpen by remember { mutableStateOf(false) }

    // Standard SSH form state
    var sshName by remember { mutableStateOf("") }
    var sshHost by remember { mutableStateOf("") }
    var sshPort by remember { mutableStateOf("22") }
    var sshUser by remember { mutableStateOf("") }
    var sshPassword by remember { mutableStateOf("") }
    var sshKeyPem by remember { mutableStateOf("") }

    val context = LocalContext.current
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted) scannerOpen = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "HOST SETUP", style = BastionType.Overline)
                Text(text = "Add host", style = BastionType.Title)
            }
            BastionPill(label = "Close", selected = false, onClick = onClose)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BastionPill(
                label = "Bastion Agent (QR)",
                selected = mode == "agent",
                onClick = { mode = "agent" }
            )
            BastionPill(
                label = "Standard SSH",
                selected = mode == "ssh",
                onClick = {
                    scannerOpen = false
                    mode = "ssh"
                }
            )
        }

        if (!errorMsg.isNullOrBlank()) {
            BastionCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = errorMsg, style = BastionType.TermSm, color = BastionColors.StatusCritical)
            }
        }

        if (mode == "agent") {
            BastionCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = "ZERO-CONFIG PAIRING", style = BastionType.Overline)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Download bastion-agent from djcapps.github.io/bastion, launch it on your PC or server, and scan the QR code that opens in your browser.",
                    style = BastionType.Body
                )
                Spacer(modifier = Modifier.height(8.dp))
                var copiedCmd by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(BastionShapes.RadiusXs)
                        .background(BastionColors.Void)
                        .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusXs)
                        .clickable {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("bastion-agent", "bastion-agent serve --pair"))
                            copiedCmd = true
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "bastion-agent serve --pair",
                        style = BastionType.TermSm,
                        color = BastionColors.Bone
                    )
                    Text(
                        text = if (copiedCmd) "COPIED" else "COPY",
                        style = BastionType.Badge,
                        color = if (copiedCmd) BastionColors.StatusOnline else BastionColors.Steel300
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                if (scannerOpen && hasCameraPerm) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(290.dp)
                            .clip(BastionShapes.RadiusSm)
                            .border(1.dp, BastionColors.Violet600, BastionShapes.RadiusSm)
                    ) {
                        QrCameraPreview(
                            onQrDetected = { code ->
                                if (code.startsWith("bastion://pair?")) {
                                    scannerOpen = false
                                    uriText = code
                                    onPairUri(code)
                                }
                            }
                        )
                        // Sharp Black Glass viewfinder reticle overlay
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val box = size.minDimension * 0.68f
                            val left = (size.width - box) / 2f
                            val top = (size.height - box) / 2f
                            val right = left + box
                            val bottom = top + box
                            val arm = 24.dp.toPx()
                            val stroke = 2.dp.toPx()
                            val c = BastionColors.Bone
                            // Top-left
                            drawLine(c, Offset(left, top), Offset(left + arm, top), stroke)
                            drawLine(c, Offset(left, top), Offset(left, top + arm), stroke)
                            // Top-right
                            drawLine(c, Offset(right - arm, top), Offset(right, top), stroke)
                            drawLine(c, Offset(right, top), Offset(right, top + arm), stroke)
                            // Bottom-left
                            drawLine(c, Offset(left, bottom), Offset(left + arm, bottom), stroke)
                            drawLine(c, Offset(left, bottom - arm), Offset(left, bottom), stroke)
                            // Bottom-right
                            drawLine(c, Offset(right - arm, bottom), Offset(right, bottom), stroke)
                            drawLine(c, Offset(right, bottom - arm), Offset(right, bottom), stroke)
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(Color(0xB3000000))
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Align bastion-agent QR inside frame",
                                style = BastionType.TermSm,
                                color = BastionColors.Bone
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    BastionPill(label = "Stop camera", selected = false, onClick = { scannerOpen = false })
                } else {
                    BastionPill(
                        label = "Scan QR code",
                        selected = true,
                        onClick = {
                            if (hasCameraPerm) {
                                scannerOpen = true
                            } else {
                                permLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(text = "PAIRING URI", style = BastionType.Overline)
                Spacer(modifier = Modifier.height(4.dp))
                BastionInputField(
                    value = uriText,
                    onValueChange = { uriText = it },
                    placeholder = "bastion://pair?v=1&name=..."
                )
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusSm)
                        .background(if (busy) BastionColors.Obsidian200 else BastionColors.Violet400)
                        .clickable(enabled = !busy && uriText.isNotBlank()) {
                            onPairUri(uriText.trim())
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = if (busy) "Pairing..." else "Pair host",
                        style = BastionType.Label,
                        color = if (busy) BastionColors.Steel400 else BastionColors.OnViolet
                    )
                }
            }
        } else {
            BastionCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = "STANDARD SSH FALLBACK", style = BastionType.Overline)
                Spacer(modifier = Modifier.height(8.dp))
                BastionInputField(sshName, { sshName = it }, "Display name (e.g. P920)")
                Spacer(modifier = Modifier.height(8.dp))
                BastionInputField(sshHost, { sshHost = it }, "Host or Tailscale IP")
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BastionInputField(sshPort, { sshPort = it }, "22", Modifier.width(86.dp))
                    BastionInputField(sshUser, { sshUser = it }, "Username", Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(8.dp))
                BastionInputField(sshPassword, { sshPassword = it }, "Password (or leave blank for key)")
                Spacer(modifier = Modifier.height(8.dp))
                BastionInputField(sshKeyPem, { sshKeyPem = it }, "OpenSSH private key PEM (optional)")
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusSm)
                        .background(BastionColors.Violet400)
                        .clickable(enabled = sshHost.isNotBlank() && sshUser.isNotBlank()) {
                            val h = SavedHost(
                                id = UUID.randomUUID().toString(),
                                name = sshName.ifBlank { sshHost.trim() },
                                kind = HostKind.SSH,
                                lanIp = sshHost.trim(),
                                port = sshPort.toIntOrNull() ?: 22,
                                os = "ssh",
                                sshUser = sshUser.trim(),
                                sshPassword = sshPassword,
                                sshKeyPem = sshKeyPem.trim()
                            )
                            onAddSshHost(h)
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(text = "Save SSH host", style = BastionType.Label, color = BastionColors.OnViolet)
                }
            }
        }
    }
}

@Composable
private fun BastionInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(BastionShapes.RadiusXs)
            .background(BastionColors.Void)
            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusXs)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, style = BastionType.TermSm, color = BastionColors.Steel400)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = BastionType.Term.copy(color = BastionColors.Bone),
            cursorBrush = SolidColor(BastionColors.Violet400),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun QrCameraPreview(onQrDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    // Restrict MLKit specifically to QR codes for 3x faster monitor/screen lock-on
    val scanner = remember {
        val opts = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(opts)
    }
    var emitted by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
            scanner.close()
        }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { imageProxy ->
                    val mediaImage = imageProxy.image
                    if (mediaImage != null && !emitted) {
                        val img = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                        scanner.process(img)
                            .addOnSuccessListener { barcodes ->
                                for (b in barcodes) {
                                    val raw = b.rawValue ?: continue
                                    if (raw.startsWith("bastion://pair?")) {
                                        emitted = true
                                        onQrDetected(raw)
                                        break
                                    }
                                }
                            }
                            .addOnCompleteListener { imageProxy.close() }
                    } else {
                        imageProxy.close()
                    }
                }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}
