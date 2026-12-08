package com.bastion.app.ui.components

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.theme.BastionColors
import kotlinx.coroutines.delay
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 120Hz native OLED Canvas VT100 terminal renderer.
 * - Zero wrap corruption during pinch-to-zoom (debounces font change -> clean PTY resize).
 * - Uses CascadiaMono.ttf with ligatures disabled (`liga=0, clig=0`) per Brand Kit spec.
 * - Renders Brand Kit Violet400 (#9A96D6) blinking cursor with 2dp architectural corners.
 */
@Composable
fun TerminalCanvas(
    termId: Long,
    renderTick: Long,
    fontSp: Float,
    onFontSpChange: (Float) -> Unit,
    onGridResized: (cols: Int, rows: Int) -> Unit,
    onTapFocus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val typeface = remember { AtlasCache.typeface(context) }

    var scrollOffset by remember(termId) { mutableIntStateOf(0) }
    var cursorBlinkOn by remember { mutableStateOf(true) }
    var lastCols by remember { mutableIntStateOf(0) }
    var lastRows by remember { mutableIntStateOf(0) }
    var pendingGrid by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(530)
            cursorBlinkOn = !cursorBlinkOn
        }
    }

    // Debounce resize by 85ms so rapid pinch-zoom or keyboard animations never flood PTY/ConPTY
    LaunchedEffect(pendingGrid) {
        val grid = pendingGrid ?: return@LaunchedEffect
        delay(85)
        if (grid.first != lastCols || grid.second != lastRows) {
            lastCols = grid.first
            lastRows = grid.second
            onGridResized(grid.first, grid.second)
        }
    }

    // Snap back to live bottom when new output arrives unless user intentionally scrolled up
    LaunchedEffect(renderTick) {
        if (scrollOffset < 0) scrollOffset = 0
    }

    val fgPaint = remember(typeface) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            isSubpixelText = true
            fontFeatureSettings = "liga=0, clig=0"
        }
    }
    val bgPaint = remember { Paint().apply { style = Paint.Style.FILL } }
    val cursorColor = BastionColors.Violet400.toArgb()

    val holder = remember {
        object {
            var cap = 0
            var glyphs = CharArray(0)
            var fg = IntArray(0)
            var bg = IntArray(0)
            val meta = IntArray(6)
        }
    }

    var liveFontSp by remember { mutableFloatStateOf(fontSp) }
    LaunchedEffect(fontSp) { liveFontSp = fontSp }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onTapFocus() })
            }
            .pointerInput(termId) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (zoom != 1f) {
                        val next = (liveFontSp * zoom).coerceIn(7.5f, 22f)
                        liveFontSp = next
                        onFontSpChange(next)
                    } else if (kotlin.math.abs(pan.y) > 4f) {
                        // Swipe down to read scrollback history, swipe up to return to live bottom
                        val linesDelta = (pan.y / 28f).roundToInt()
                        if (linesDelta != 0) {
                            scrollOffset = max(0, scrollOffset + linesDelta)
                        }
                    }
                }
            }
    ) {
        // Subscribe to renderTick & cursorBlinkOn cleanly
        val _tick = renderTick
        val _blink = cursorBlinkOn

        if (termId <= 0L || size.width < 40f || size.height < 40f) return@Canvas

        val textPx = with(density) { liveFontSp.sp.toPx() }
        fgPaint.textSize = textPx
        val fm = fgPaint.fontMetrics
        val cellW = fgPaint.measureText("M").coerceAtLeast(4f)
        val cellH = (fm.descent - fm.ascent + fm.leading).coerceAtLeast(8f)
        val baseline = -fm.ascent

        val padX = 8f
        val padY = 4f
        val cols = floor((size.width - padX * 2f) / cellW).toInt().coerceIn(24, 240)
        val rows = floor((size.height - padY * 2f) / cellH).toInt().coerceIn(6, 160)

        if (cols != lastCols || rows != lastRows) {
            pendingGrid = cols to rows
        }

        val need = max(cols * rows, max(1, lastCols * lastRows)) * 2
        if (holder.cap < need) {
            holder.cap = need
            holder.glyphs = CharArray(need)
            holder.fg = IntArray(need)
            holder.bg = IntArray(need)
        }

        val ok = BastionNative.termSnapshot(
            termId = termId,
            scrollOffset = scrollOffset,
            outGlyphs = holder.glyphs,
            outFg = holder.fg,
            outBg = holder.bg,
            outMeta = holder.meta
        )
        if (!ok) return@Canvas

        val sCols = holder.meta[0]
        val sRows = holder.meta[1]
        val curCol = holder.meta[2]
        val curRow = holder.meta[3]
        val curVis = holder.meta[4] != 0
        val sbLen = holder.meta[5]
        if (scrollOffset > sbLen) scrollOffset = sbLen

        val nc = drawContext.canvas.nativeCanvas
        val drawRows = minOf(sRows, rows)
        val drawCols = minOf(sCols, cols)
        val glyphs = holder.glyphs
        val fgArr = holder.fg
        val bgArr = holder.bg
        val voidArgb = 0xFF000000.toInt()

        for (r in 0 until drawRows) {
            val rowBase = r * sCols
            val topY = padY + r * cellH
            val baseY = topY + baseline

            // Background spans (skip pure Void black so OLED stays untouched)
            var c = 0
            while (c < drawCols) {
                val bgc = bgArr[rowBase + c]
                if (bgc == voidArgb || bgc == 0) {
                    c++
                    continue
                }
                val start = c
                c++
                while (c < drawCols && bgArr[rowBase + c] == bgc) c++
                bgPaint.color = bgc
                nc.drawRect(padX + start * cellW, topY, padX + c * cellW + 0.5f, topY + cellH + 0.5f, bgPaint)
            }

            // Foreground runs
            c = 0
            while (c < drawCols) {
                if (glyphs[rowBase + c] == ' ') {
                    c++
                    continue
                }
                val fgc = fgArr[rowBase + c]
                val start = c
                c++
                while (c < drawCols && fgArr[rowBase + c] == fgc && glyphs[rowBase + c] != ' ') c++
                fgPaint.color = fgc
                nc.drawText(glyphs, rowBase + start, c - start, padX + start * cellW, baseY, fgPaint)
            }
        }

        // Violet400 cursor block (Brand Kit spec: 2dp architectural corners)
        if (curVis && _blink && curRow in 0 until drawRows && curCol in 0 until drawCols) {
            bgPaint.color = cursorColor
            val cx = padX + curCol * cellW
            val cy = padY + curRow * cellH
            nc.drawRoundRect(cx, cy + cellH * 0.1f, cx + cellW * 0.85f, cy + cellH * 0.95f, 3f, 3f, bgPaint)
        }
    }
}
