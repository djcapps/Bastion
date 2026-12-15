package com.bastion.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.ui.semantics.*
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.verticalScroll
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun PairScreen(
    stage: String?,
    startScan: Boolean,
    errorMsg: String?,
    onPairUri: (String) -> Unit,
    onNewCode: () -> Unit,
    onRetry: (() -> Unit)?,
    offerVpn: Boolean,
    onClose: () -> Unit
) {
    var uriText by remember { mutableStateOf("") }
    var scannerOpen by remember { mutableStateOf(false) }
    var scannerError by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val cameraPermission = Manifest.permission.CAMERA
    fun permissionGranted() = ContextCompat.checkSelfPermission(context, cameraPermission) == PackageManager.PERMISSION_GRANTED
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        scannerOpen = granted
        denied = !granted
        scannerError = if (granted) null else "Camera access is off. Paste a pairing link or choose a QR image."
    }
    fun scan() {
        onNewCode()
        scannerError = null
        if (permissionGranted()) { scannerOpen = true; denied = false }
        else permission.launch(cameraPermission)
    }
    val submit by rememberUpdatedState(onPairUri)
    fun detected(code: String) {
        scannerOpen = false
        scannerError = null
        uriText = ""
        submit(code.trim())
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && stage == null) scope.launch {
            reading = true
            val code = withContext(Dispatchers.IO) { runCatching { readImage(context, uri) }.getOrNull() }
            reading = false
            if (code == null) scannerError = "No Bastion code found. Choose the full, uncropped QR image."
            else detected(code)
        }
    }
    LaunchedEffect(Unit) { if (startScan && stage == null) scan() }
    LaunchedEffect(stage, scannerOpen, scannerError, errorMsg) { scroll.scrollTo(0) }
    BackHandler(scannerOpen) { scannerOpen = false }
    BoxWithConstraints(Modifier.fillMaxSize().background(BastionColors.Void).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        val previewHeight = (maxHeight - 158.dp).coerceIn(152.dp, 430.dp)
        Column(Modifier.widthIn(max = 490.dp).fillMaxWidth().verticalScroll(scroll)
            .padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pair workstation", style = BastionType.Title, modifier = Modifier.weight(1f))
                TextButton(onClick = { scannerOpen = false; onClose() }) { Text("Close") }
            }
            HorizontalDivider(color = BastionColors.Hairline)
            if (stage != null || reading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stage ?: "Reading QR image…", style = BastionType.Heading,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                return@Column
            }
            if (scannerOpen) {
                Box(Modifier.fillMaxWidth().height(previewHeight).clip(BastionShapes.RadiusSm)
                    .border(1.dp, BastionColors.ActionEdge, BastionShapes.RadiusSm)) {
                    val lifecycle = LocalLifecycleOwner.current.lifecycle
                    val current by lifecycle.currentStateAsState()
                    if (current == Lifecycle.State.RESUMED) QrCameraPreview(
                        onError = { scannerOpen = false; scannerError = it },
                        onQrDetected = {
                            if (scannerOpen && lifecycle.currentState == Lifecycle.State.RESUMED) detected(it)
                        }
                    )
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = size.minDimension * .39f
                        val arm = 22.dp.toPx()
                        for (x in listOf(-1,1)) for (y in listOf(-1,1)) {
                            val corner = center + Offset(radius*x, radius*y)
                            drawLine(Color.White, corner, corner - Offset(arm*x,0f), 2.dp.toPx())
                            drawLine(Color.White, corner, corner - Offset(0f,arm*y), 2.dp.toPx())
                        }
                    }
                }
                Text("Center the code from Bastion Agent.", style = BastionType.Body)
                OutlinedButton(onClick = { scannerOpen = false }, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop camera and use a link")
                }
                return@Column
            }
            (scannerError ?: errorMsg)?.let {
                Text(it, style = BastionType.Body, color = BastionColors.StatusWarn,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (onRetry != null && scannerError == null) {
                    if (offerVpn) TailscaleHelp()
                    GlassAction("Try again", onRetry)
                }
            }
            Text("Use a code from a computer you trust. Pairing sends your phone model and public key to its agent. Images stay on this phone.",
                style = BastionType.Body)
            if (!denied) ScanAction(::scan)
            Text("ONE-TIME LINK", style = BastionType.Overline)
            BastionInputField(uriText, { if (it.length <= 8192) {
                if (uriText.isEmpty()) onNewCode()
                uriText = it
                scannerError = null
            } },
                "Paste the link from Bastion Agent")
            if (uriText.isNotBlank()) GlassAction("Pair workstation", { detected(uriText) })
            else GlassAction("Paste link", {
                onNewCode()
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                val value = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                if (value.length <= 8192 && value.startsWith("bastion://pair?")) uriText = value
                else scannerError = "Copy the pairing link on your computer, then paste it here."
            })
            OutlinedButton(onClick = {
                scannerError = null
                onNewCode()
                runCatching { pickImage.launch("image/*") }.onFailure {
                    scannerError = "No image picker available. Scan the code or paste a link."
                }
            },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), border = glassBorder,
                shape = BastionShapes.RadiusSm) { Text("Choose QR image") }
            if (denied) {
                val settings = !permissionGranted() && context is Activity &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(context, cameraPermission)
                TextButton(onClick = {
                    if (settings && !permissionGranted()) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)))
                        }.onFailure { scannerError = "Open Android Settings and allow camera access for Bastion." }
                    } else scan()
                }) { Text(if (settings) "Camera settings" else "Try camera again") }
            }
            HorizontalDivider(color = BastionColors.Hairline)
            Text("Running a headless server?", style = BastionType.Heading)
            var copied by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().blackGlass().clickable {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Bastion", "bastion-agent serve --pair"))
                copied = true
            }.heightIn(min = 48.dp).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("bastion-agent serve --pair", style = BastionType.TermSm, modifier = Modifier.weight(1f))
                Text(if (copied) "COPIED" else "COPY", style = BastionType.Badge,
                    color = if (copied) BastionColors.StatusOnline else BastionColors.Steel300)
            }
        }
    }
}

private fun readImage(context: Context, uri: Uri): String? {
    if (uri.scheme != "content") return null
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(((maxOf(info.size.width, info.size.height) + 2047) / 2048).coerceAtLeast(1))
    }
    return try {
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        PairQr().image(image.width, image.height, pixels)
    } finally {
        image.recycle()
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
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation(),
            textStyle = BastionType.Term.copy(color = BastionColors.Bone),
            cursorBrush = SolidColor(BastionColors.Bone),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun QrCameraPreview(onError: (String) -> Unit, onQrDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember(context) { PreviewView(context) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    val reportError by rememberUpdatedState(onError)
    val reportCode by rememberUpdatedState(onQrDetected)
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        val active = camera
        if (active?.cameraInfo?.hasFlashUnit() == true) {
            IconButton(onClick = {
                val next = !torch
                val future = active.cameraControl.enableTorch(next)
                future.addListener({
                    runCatching { future.get() }.onSuccess { torch = next }.onFailure { torch = false }
                }, ContextCompat.getMainExecutor(context))
            }, modifier = Modifier.align(Alignment.TopEnd).background(Color(0x99000000))) {
                Icon(if (torch) Icons.Outlined.FlashlightOff else Icons.Outlined.FlashlightOn,
                    if (torch) "Turn off light" else "Turn on light")
            }
        }
    }

    DisposableEffect(previewView, lifecycleOwner) {
        val active = AtomicBoolean(true)
        val analyzer = Executors.newSingleThreadExecutor()
        val reader = PairQr()
        val main = ContextCompat.getMainExecutor(context)
        fun cameraUnavailable() {
            if (active.getAndSet(false)) reportError("Camera unavailable. Choose a QR image or paste the pairing link.")
        }
        val cameraObserver = Observer<CameraState> { state ->
            if (state.error?.type == CameraState.ErrorType.CRITICAL) cameraUnavailable()
        }
        val providerFuture = runCatching { ProcessCameraProvider.getInstance(context) }
            .getOrElse {
                cameraUnavailable()
                return@DisposableEffect onDispose { analyzer.shutdown() }
            }
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
        val resolution = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1280, 720),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(resolution)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(analyzer) { frame ->
            try {
                if (active.get()) {
                    val y = frame.planes[0]
                    val code = reader.frame(y.buffer, frame.width, frame.height, y.rowStride)
                    if (code != null) main.execute { if (active.getAndSet(false)) reportCode(code) }
                }
            } catch (_: RuntimeException) {
                main.execute { if (active.getAndSet(false)) reportError("Can’t read camera frames. Choose an image or paste the link.") }
            } finally {
                frame.close()
            }
        }
        providerFuture.addListener({
            if (active.get()) {
                try {
                    provider = providerFuture.get()
                    val selected = if (provider?.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) == true)
                        CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    camera = provider?.bindToLifecycle(lifecycleOwner, selected, preview, analysis)
                    camera?.cameraInfo?.cameraState?.observe(lifecycleOwner, cameraObserver)
                } catch (_: Exception) {
                    cameraUnavailable()
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            active.set(false)
            camera?.cameraInfo?.cameraState?.removeObserver(cameraObserver)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            analyzer.shutdown()
            camera = null
        }
    }
}
