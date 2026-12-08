package com.bastion.app.ui.components

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.bastion.app.data.CharacterEntry
import com.bastion.app.data.RenderStyle
import com.bastion.app.nativebridge.BastionNative
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared singleton cache of loaded Rust atlas handles and CascadiaMono Typeface.
 * Bundled CascadiaMono.ttf guarantees 256/256 native monospace Braille alignment.
 */
object AtlasCache {
    private val lock = Any()
    private val loaded = mutableMapOf<String, Long>()
    private var cascadiaTypeface: Typeface? = null

    fun typeface(context: Context): Typeface {
        cascadiaTypeface?.let { return it }
        synchronized(lock) {
            cascadiaTypeface?.let { return it }
            val tf = Typeface.createFromAsset(context.assets, "fonts/CascadiaMono.ttf")
            cascadiaTypeface = tf
            return tf
        }
    }

    fun getOrLoad(context: Context, character: CharacterEntry, style: RenderStyle): Long {
        val path = when (style) {
            RenderStyle.BRAILLE -> character.braillePath
            RenderStyle.HYBRID -> character.hybridPath
        }
        val key = "${character.id}:${style.name}:$path"
        loaded[key]?.let { return it }
        synchronized(lock) {
            loaded[key]?.let { return it }
            val bytes = if (character.isBundled) {
                context.assets.open(path).use { it.readBytes() }
            } else {
                File(path).readBytes()
            }
            val id = BastionNative.atlasLoad(bytes)
            if (id > 0) loaded[key] = id
            return id
        }
    }
}

/**
 * 60-120 Hz native OLED Canvas Dark Crusader renderer.
 * Renders DKB2 (Braille 2x4) and DKH2 (Hybrid Shaded Gothic ASCII) directly from Rust flat buffers
 * with live violet-white magic pulse and smooth touch-drag turntable control.
 */
@Composable
fun CrusaderCanvas(
    character: CharacterEntry,
    style: RenderStyle,
    magicPulse: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val typeface = remember { AtlasCache.typeface(context) }

    var atlasId by remember { mutableLongStateOf(-1L) }
    var atlasDims by remember { mutableStateOf(144 to 90) }
    var angleDeg by remember { mutableFloatStateOf(22.5f) }
    var pulseTime by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(character.id, style) {
        val loaded = withContext(Dispatchers.IO) {
            val id = runCatching { AtlasCache.getOrLoad(context, character, style) }.getOrDefault(-1L)
            val dims = IntArray(2)
            val wh = if (id > 0L && BastionNative.atlasDimensions(id, dims) && dims[0] > 0 && dims[1] > 0) {
                dims[0] to dims[1]
            } else {
                144 to 90
            }
            id to wh
        }
        atlasId = loaded.first
        atlasDims = loaded.second
    }

    // Smooth VSync frame clock (~45 deg/sec = 8.0s per full 360-deg revolution)
    LaunchedEffect(paused, magicPulse) {
        var lastNs = 0L
        while (isActive) {
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / 1_000_000_000.0f).coerceAtMost(0.05f)
                    if (!paused && !dragging) {
                        angleDeg = (angleDeg + dt * 45.0f) % 360.0f
                    }
                    if (magicPulse) {
                        pulseTime += dt
                    }
                }
                lastNs = nowNs
            }
        }
    }

    // Reusable paints & flat cell buffers (zero per-frame heap churn)
    val fgPaint = remember(typeface) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            isSubpixelText = true
            fontFeatureSettings = "liga=0, clig=0"
        }
    }
    val bgPaint = remember { Paint().apply { this.style = Paint.Style.FILL } }

    val bufHolder = remember {
        object {
            var cols = 0
            var rows = 0
            var glyphs = CharArray(0)
            var fg = IntArray(0)
            var bg = IntArray(0)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, dragAmount ->
                    change.consume()
                    angleDeg = (angleDeg - dragAmount * 0.45f).mod(360.0f)
                }
            }
    ) {
        val aid = atlasId
        if (aid <= 0L || size.width < 32f || size.height < 32f) return@Canvas

        // Render at the atlas's exact native (cols, rows) grid & 8x13 (1.625) cell aspect ratio
        // so tight-cropped Hybrid & Braille atlases fill 96% of the viewport with zero squashing!
        val cols = atlasDims.first.coerceIn(16, 160)
        val rows = atlasDims.second.coerceIn(16, 120)
        val aspectHPerW = 1.625f
        val maxCellWByW = (size.width * 0.96f) / cols.toFloat()
        val maxCellWByH = (size.height * 0.96f) / (rows * aspectHPerW)
        val cellW = min(maxCellWByW, maxCellWByH)
        val cellH = cellW * aspectHPerW
        val fittedW = cols * cellW
        val fittedH = rows * cellH
        val offsetX = (size.width - fittedW) * 0.5f
        val offsetY = (size.height - fittedH) * 0.5f

        val total = cols * rows
        if (bufHolder.cols != cols || bufHolder.rows != rows) {
            bufHolder.cols = cols
            bufHolder.rows = rows
            bufHolder.glyphs = CharArray(total)
            bufHolder.fg = IntArray(total)
            bufHolder.bg = IntArray(total)
        }

        val ok = BastionNative.atlasRender(
            atlasId = aid,
            angleDeg = angleDeg,
            cols = cols,
            rows = rows,
            pulseEnabled = magicPulse,
            pulseTime = pulseTime,
            outGlyphs = bufHolder.glyphs,
            outFg = bufHolder.fg,
            outBg = bufHolder.bg
        )
        if (!ok) return@Canvas

        // Tune textSize so CascadiaMono glyph advance matches cellW accurately
        fgPaint.textSize = cellH * 0.96f
        val measuredW = fgPaint.measureText("M").coerceAtLeast(1f)
        fgPaint.textScaleX = cellW / measuredW
        fgPaint.isFakeBoldText = (style == RenderStyle.HYBRID)
        val fm = fgPaint.fontMetrics
        val baselineOffset = -fm.ascent

        val nc = drawContext.canvas.nativeCanvas
        val glyphs = bufHolder.glyphs
        val fgArr = bufHolder.fg
        val bgArr = bufHolder.bg

        for (r in 0 until rows) {
            val rowBase = r * cols
            val topY = offsetY + r * cellH
            val baseY = topY + baselineOffset

            // 1. Draw non-black background bloom spans (Hybrid mode violet halo/sword bloom)
            if (style == RenderStyle.HYBRID) {
                var c = 0
                while (c < cols) {
                    val bgc = bgArr[rowBase + c]
                    if (bgc == 0) {
                        c++
                        continue
                    }
                    val start = c
                    c++
                    while (c < cols && bgArr[rowBase + c] == bgc) c++
                    bgPaint.color = bgc
                    nc.drawRect(
                        offsetX + start * cellW,
                        topY,
                        offsetX + c * cellW + 0.5f,
                        topY + cellH + 0.5f,
                        bgPaint
                    )
                }
            }

            // 2. Draw contiguous same-color foreground runs (fast native drawText)
            var c = 0
            while (c < cols) {
                val fgc = fgArr[rowBase + c]
                if (fgc == 0 || glyphs[rowBase + c] == ' ') {
                    c++
                    continue
                }
                val start = c
                c++
                while (c < cols && fgArr[rowBase + c] == fgc && glyphs[rowBase + c] != ' ') c++
                fgPaint.color = fgc
                nc.drawText(glyphs, rowBase + start, c - start, offsetX + start * cellW, baseY, fgPaint)
            }
        }
    }
}
