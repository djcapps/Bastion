package com.bastion.app.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bastion.app.data.*
import com.bastion.app.ui.components.CrusaderCanvas
import com.bastion.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

private val MAGIC_OPTIONS = listOf(
    "auto" to "Auto",
    "umbral_violet" to "Umbral",
    "solar_gold" to "Gold",
    "ember_crimson" to "Crimson",
    "arcane_cyan" to "Cyan",
    "blight_emerald" to "Emerald",
    "frost_ice" to "Frost"
)

@Composable
fun CharactersScreen(
    characters: List<CharacterEntry>,
    selectedChar: CharacterEntry,
    renderStyle: RenderStyle,
    magicPulse: Boolean,
    initialStudioUrl: String,
    registry: CharacterRegistry,
    onSelectChar: (CharacterEntry) -> Unit,
    onDeleteChar: (CharacterEntry) -> Unit,
    onCharacterInstalled: (CharacterEntry) -> Unit,
    onSaveStudioUrl: (String) -> Unit,
    onToggleStyle: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var studioUrl by remember { mutableStateOf(initialStudioUrl) }
    var studioStatus by remember { mutableStateOf<String?>(null) }
    var studioOnline by remember { mutableStateOf(false) }
    var remoteRoster by remember { mutableStateOf<List<RemoteRosterItem>>(emptyList()) }

    // Bake job state
    var charName by remember { mutableStateOf("") }
    var promptText by remember { mutableStateOf("") }
    var selectedMagic by remember { mutableStateOf("auto") }
    var pickedImageUri by remember { mutableStateOf<Uri?>(null) }
    var jobBusy by remember { mutableStateOf(false) }
    var jobProgress by remember { mutableIntStateOf(0) }
    var jobStage by remember { mutableStateOf("") }
    var jobError by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        pickedImageUri = uri
    }

    fun checkStudio() {
        val base = studioUrl.trim().trimEnd('/')
        onSaveStudioUrl(base)
        if (base.isBlank()) {
            studioOnline = false
            studioStatus = "Enter your self-hosted Bastion Studio URL (optional)"
            remoteRoster = emptyList()
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) { fetchStudioHealthAndRoster(base) }
            studioOnline = res.first
            studioStatus = res.second
            remoteRoster = res.third
        }
    }

    LaunchedEffect(Unit) {
        checkStudio()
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
        // --- Header ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "CHARACTER ROSTER & STUDIO", style = BastionType.Overline)
                Text(text = selectedChar.name, style = BastionType.Title)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BastionPill(
                    label = if (renderStyle == RenderStyle.BRAILLE) "Braille" else "Hybrid",
                    selected = true,
                    onClick = onToggleStyle
                )
                BastionPill(label = "Close", selected = false, onClick = onClose)
            }
        }

        // --- Live 60 FPS Character Preview ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(BastionShapes.RadiusSm)
                .background(BastionColors.Void)
                .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusSm)
        ) {
            CrusaderCanvas(
                character = selectedChar,
                style = renderStyle,
                magicPulse = magicPulse,
                paused = false
            )
        }

        // --- Preloaded & Installed Roster ---
        BastionCard(modifier = Modifier.fillMaxWidth()) {
            Text(text = "INSTALLED ROSTER (${characters.size})", style = BastionType.Overline)
            Spacer(modifier = Modifier.height(8.dp))
            characters.forEach { entry ->
                val equipped = entry.id == selectedChar.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(BastionShapes.RadiusSm)
                        .background(if (equipped) BastionColors.VioletWash else BastionColors.Obsidian200)
                        .border(
                            1.dp,
                            if (equipped) BastionColors.Violet600 else BastionColors.Hairline,
                            BastionShapes.RadiusSm
                        )
                        .clickable { onSelectChar(entry) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = entry.name, style = BastionType.Heading)
                        Text(
                            text = "${entry.magicPreset} · ${if (entry.isBundled) "preloaded" else "studio"}",
                            style = BastionType.TermSm
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (equipped) "EQUIPPED" else "EQUIP",
                            style = BastionType.Badge,
                            color = if (equipped) BastionColors.StatusOnline else BastionColors.Steel300
                        )
                        if (!entry.isBundled) {
                            BastionPill(
                                label = "Del",
                                destructive = true,
                                onClick = { onDeleteChar(entry) }
                            )
                        }
                    }
                }
            }
        }

        // --- Remote Bastion Studio API Card ---
        BastionCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "BASTION STUDIO API", style = BastionType.Overline)
                StatusBadge(status = if (studioOnline) HostStatus.ONLINE else HostStatus.OFFLINE)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StudioInput(
                    value = studioUrl,
                    onValueChange = { studioUrl = it },
                    placeholder = "http://100.80.9.20:8765",
                    modifier = Modifier.weight(1f)
                )
                BastionPill(label = "Sync", selected = false, onClick = { checkStudio() })
            }
            if (!studioStatus.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = studioStatus!!, style = BastionType.TermSm)
            }

            // Remote pre-baked characters on Studio VM available for 1-tap download
            if (remoteRoster.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(text = "STUDIO LIBRARY", style = BastionType.Overline)
                Spacer(modifier = Modifier.height(6.dp))
                remoteRoster.forEach { item ->
                    val alreadyLocal = characters.any { it.id == item.id }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(BastionShapes.RadiusSm)
                            .background(BastionColors.Obsidian200)
                            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusSm)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = item.name, style = BastionType.Heading)
                            val mb = (item.brailleBytes + item.hybridBytes) / (1024f * 1024f)
                            Text(
                                text = String.format("%s · %.1f MB", item.magicPreset, mb),
                                style = BastionType.TermSm
                            )
                        }
                        BastionPill(
                            label = if (alreadyLocal) "Installed" else "Download",
                            selected = !alreadyLocal,
                            onClick = {
                                if (!jobBusy) {
                                    jobBusy = true
                                    jobStage = "downloading"
                                    jobProgress = 50
                                    jobError = null
                                    val base = studioUrl.trim().trimEnd('/')
                                    scope.launch {
                                        val downloaded = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val b = httpGetBytes("$base${item.brailleUrl}")
                                                val h = httpGetBytes("$base${item.hybridUrl}")
                                                registry.saveDownloadedCharacter(item.id, item.name, item.magicPreset, b, h)
                                            }
                                        }
                                        jobBusy = false
                                        downloaded.onSuccess {
                                            onCharacterInstalled(it)
                                        }.onFailure {
                                            jobError = it.message ?: "Download failed"
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }

            // Generate New Character via Isolated Studio API
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = "BAKE NEW CHARACTER", style = BastionType.Overline)
            Spacer(modifier = Modifier.height(6.dp))
            StudioInput(
                value = charName,
                onValueChange = { charName = it },
                placeholder = "Name (e.g. Obsidian Paladin)"
            )
            Spacer(modifier = Modifier.height(8.dp))
            StudioInput(
                value = promptText,
                onValueChange = { promptText = it },
                placeholder = "Prompt (optional if image selected)"
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MAGIC_OPTIONS.forEach { (id, label) ->
                    BastionPill(
                        label = label,
                        selected = selectedMagic == id,
                        onClick = { selectedMagic = id }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BastionPill(
                    label = if (pickedImageUri != null) "Image selected" else "Pick image",
                    selected = pickedImageUri != null,
                    onClick = { imagePicker.launch("image/*") }
                )
                Box(
                    modifier = Modifier
                        .clip(BastionShapes.RadiusSm)
                        .background(if (jobBusy) BastionColors.Obsidian200 else BastionColors.Violet400)
                        .clickable(enabled = !jobBusy && charName.isNotBlank() && (pickedImageUri != null || promptText.isNotBlank())) {
                            jobBusy = true
                            jobProgress = 5
                            jobStage = "uploading"
                            jobError = null
                            val base = studioUrl.trim().trimEnd('/')
                            onSaveStudioUrl(base)
                            scope.launch {
                                val res = runBakeAndDownload(
                                    context = context,
                                    registry = registry,
                                    baseUrl = base,
                                    name = charName.trim(),
                                    prompt = promptText.trim(),
                                    magicPreset = selectedMagic,
                                    imageUri = pickedImageUri,
                                    onProgress = { p, st ->
                                        jobProgress = p
                                        jobStage = st
                                    }
                                )
                                jobBusy = false
                                res.onSuccess { entry ->
                                    charName = ""
                                    promptText = ""
                                    pickedImageUri = null
                                    onCharacterInstalled(entry)
                                    checkStudio()
                                }.onFailure { err ->
                                    jobError = err.message ?: "Bake failed"
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = if (jobBusy) "Baking $jobProgress%" else "Bake 360°",
                        style = BastionType.Label,
                        color = if (jobBusy) BastionColors.Steel400 else BastionColors.OnViolet
                    )
                }
            }

            if (jobBusy) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = "$jobStage · $jobProgress%", style = BastionType.TermSm, color = BastionColors.Bone)
            }
            if (!jobError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = jobError!!, style = BastionType.TermSm, color = BastionColors.StatusCritical)
            }
        }
    }
}

@Composable
private fun StudioInput(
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

private fun fetchStudioHealthAndRoster(baseUrl: String): Triple<Boolean, String, List<RemoteRosterItem>> {
    return try {
        val healthJson = JSONObject(String(httpGetBytes("$baseUrl/v1/health")))
        val baker = healthJson.optString("baker", "DKB2+DKH2")
        val gpu = healthJson.optJSONObject("gpu_worker")
        val gpuOnline = gpu?.optBoolean("online", false) == true
        val gpuHost = gpu?.optString("host_name", "") ?: ""
        val statusLine = if (gpuOnline) {
            "$baker · GPU worker: $gpuHost"
        } else {
            "$baker · CPU baker (GPU worker offline)"
        }

        val rosterJson = JSONObject(String(httpGetBytes("$baseUrl/v1/roster")))
        val arr = rosterJson.optJSONArray("characters")
        val list = mutableListOf<RemoteRosterItem>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    RemoteRosterItem(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        magicPreset = o.optString("magic_preset", "umbral_violet"),
                        brailleUrl = o.getString("braille_url"),
                        hybridUrl = o.getString("hybrid_url"),
                        brailleBytes = o.optLong("braille_bytes"),
                        hybridBytes = o.optLong("hybrid_bytes")
                    )
                )
            }
        }
        Triple(true, statusLine, list)
    } catch (e: Exception) {
        Triple(false, "Unreachable: ${e.message ?: "timeout"}", emptyList())
    }
}

private suspend fun runBakeAndDownload(
    context: Context,
    registry: CharacterRegistry,
    baseUrl: String,
    name: String,
    prompt: String,
    magicPreset: String,
    imageUri: Uri?,
    onProgress: (Int, String) -> Unit
): Result<CharacterEntry> = runCatching {
    val imgBytes = withContext(Dispatchers.IO) {
        imageUri?.let { uri ->
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
    }
    val jobObj = withContext(Dispatchers.IO) {
        postMultipartJob(baseUrl, name, prompt, magicPreset, imgBytes)
    }
    val jobId = jobObj.getString("job_id")
    var brailleUrl = ""
    var hybridUrl = ""
    var charId = jobObj.getString("char_id")
    var resolvedMagic = magicPreset

    while (true) {
        delay(800)
        val poll = withContext(Dispatchers.IO) {
            JSONObject(String(httpGetBytes("$baseUrl/v1/jobs/$jobId")))
        }
        val st = poll.optString("status")
        val pct = poll.optInt("progress_pct", 0)
        val stage = poll.optString("stage", st)
        onProgress(pct, stage)
        when (st) {
            "ready" -> {
                charId = poll.getString("char_id")
                brailleUrl = poll.getString("braille_url")
                hybridUrl = poll.getString("hybrid_url")
                resolvedMagic = poll.optString("magic_preset", magicPreset)
                break
            }
            "failed" -> error(poll.optString("error", "Studio job failed"))
        }
    }

    onProgress(98, "downloading_atlases")
    withContext(Dispatchers.IO) {
        val b = httpGetBytes("$baseUrl$brailleUrl")
        val h = httpGetBytes("$baseUrl$hybridUrl")
        registry.saveDownloadedCharacter(charId, name, resolvedMagic, b, h)
    }
}

private fun httpGetBytes(urlStr: String): ByteArray {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        connectTimeout = 5000
        readTimeout = 30000
        requestMethod = "GET"
    }
    return try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val data = stream?.use { it.readBytes() } ?: ByteArray(0)
        if (code !in 200..299) error("HTTP $code: ${String(data).take(160)}")
        data
    } finally {
        conn.disconnect()
    }
}

private fun postMultipartJob(
    baseUrl: String,
    name: String,
    prompt: String,
    magicPreset: String,
    imageBytes: ByteArray?
): JSONObject {
    val boundary = "BastionBoundary${UUID.randomUUID().toString().replace("-", "")}"
    val bodyOut = ByteArrayOutputStream()
    val dos = DataOutputStream(bodyOut)

    fun writeField(key: String, value: String) {
        dos.writeBytes("--$boundary\r\n")
        dos.writeBytes("Content-Disposition: form-data; name=\"$key\"\r\n\r\n")
        dos.write(value.toByteArray(Charsets.UTF_8))
        dos.writeBytes("\r\n")
    }

    writeField("name", name)
    writeField("prompt", prompt)
    writeField("magic_preset", magicPreset)
    writeField("widths", "144")
    writeField("steps", "240")

    if (imageBytes != null && imageBytes.isNotEmpty()) {
        dos.writeBytes("--$boundary\r\n")
        dos.writeBytes("Content-Disposition: form-data; name=\"image\"; filename=\"character.png\"\r\n")
        dos.writeBytes("Content-Type: image/png\r\n\r\n")
        dos.write(imageBytes)
        dos.writeBytes("\r\n")
    }
    dos.writeBytes("--$boundary--\r\n")
    dos.flush()

    val payload = bodyOut.toByteArray()
    val conn = (URL("$baseUrl/v1/jobs").openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 30000
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        setFixedLengthStreamingMode(payload.size)
    }
    return try {
        conn.outputStream.use { it.write(payload) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { String(it.readBytes()) } ?: ""
        if (code !in 200..299) error("HTTP $code: ${text.take(200)}")
        JSONObject(text)
    } finally {
        conn.disconnect()
    }
}
