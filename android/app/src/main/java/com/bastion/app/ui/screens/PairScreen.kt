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
import com.bastion.app.ui.theme.*
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun PairScreen(
    busy: Boolean,
    errorMsg: String?,
    onPairUri: (String) -> Unit,
    onClose: () -> Unit
) {
    var uriText by remember { mutableStateOf("") }
    var scannerOpen by remember { mutableStateOf(false) }
    var scannerError by remember { mutableStateOf<String?>(null) }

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
        scannerOpen = granted
        scannerError = if (granted) null else "Camera permission is required for scanning. You can also paste a pairing URI."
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
                Text(text = "Pair workstation", style = BastionType.Title)
            }
            BastionPill(label = "Close", selected = false, onClick = onClose)
        }

        val error = scannerError ?: errorMsg
        if (!error.isNullOrBlank()) {
            BastionCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = error, style = BastionType.TermSm, color = BastionColors.StatusCritical)
            }
        }

        BastionCard(modifier = Modifier.fillMaxWidth()) {
            Text(text = "WORKSTATION", style = BastionType.Overline)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Run this command on the workstation, then scan its QR code or paste the pairing URI below.",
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
                        onError = { message -> scannerOpen = false; scannerError = message },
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
                        scannerError = null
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
private fun QrCameraPreview(onError: (String) -> Unit, onQrDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember(context) { PreviewView(context) }
    val reportError by rememberUpdatedState(onError)
    val reportCode by rememberUpdatedState(onQrDetected)
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

    DisposableEffect(previewView, lifecycleOwner) {
        val active = AtomicBoolean(true)
        val analyzer = Executors.newSingleThreadExecutor()
        val options = BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        val scanner = BarcodeScanning.getClient(options)
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
        val resolution = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1280, 720),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(resolution)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(analyzer) { frame ->
            val mediaImage = frame.image
            if (mediaImage == null || !active.get()) {
                frame.close()
            } else {
                val image = InputImage.fromMediaImage(mediaImage, frame.imageInfo.rotationDegrees)
                scanner.process(image).addOnSuccessListener { codes ->
                    val uri = codes.firstNotNullOfOrNull { code ->
                        code.rawValue?.takeIf { it.startsWith("bastion://pair?") }
                    }
                    if (uri != null && active.getAndSet(false)) reportCode(uri)
                }.addOnFailureListener {
                    if (active.getAndSet(false)) reportError("Could not scan the camera image. Try scanning again or paste the pairing URI.")
                }.addOnCompleteListener { frame.close() }
            }
        }
        providerFuture.addListener({
            if (active.get()) {
                try {
                    provider = providerFuture.get()
                    provider?.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) {
                    if (active.getAndSet(false)) reportError("Could not open the back camera. Try scanning again or paste the pairing URI.")
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            active.set(false)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            analyzer.shutdown()
            scanner.close()
        }
    }
}
