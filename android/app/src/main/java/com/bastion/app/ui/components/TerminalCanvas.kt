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
import com.bastion.app.data.SessionState
import com.bastion.app.nativebridge.BastionNative
import com.bastion.app.ui.theme.BastionColors
import kotlinx.coroutines.delay
import kotlin.math.floor
import kotlin.math.max

private const val MAX_COLUMNS = 240

/**
 * OLED canvas for the live terminal and its scrollback.
 * - Zero wrap corruption during pinch-to-zoom (debounces font change -> clean PTY resize).
 * - Uses CascadiaMono.ttf with ligatures disabled (`liga=0, clig=0`) per Brand Kit spec.
 * - Renders white blinking cursor with 2dp architectural corners.
 */
@Composable
fun TerminalCanvas(
    termId: Long,
    renderTick: Long,
    sessionState: SessionState,
    fontSp: Float,
    onFontSpChange: (Float) -> Unit,
    onGridResized: (cols: Int, rows: Int) -> Unit,
    scrollOffset: Int,
    onScroll: (Int) -> Unit,
    onSelectLine: (scrollOffset: Int, row: Int) -> Unit,
    onTapFocus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val typeface = remember { AtlasCache.typeface(context) }

    val currentScroll by rememberUpdatedState(scrollOffset)
    val updateScroll by rememberUpdatedState(onScroll)
    var cursorBlinkOn by remember { mutableStateOf(true) }
    var lastCols by remember(termId, sessionState) { mutableIntStateOf(0) }
    var lastRows by remember(termId, sessionState) { mutableIntStateOf(0) }
    var pendingGrid by remember(termId, sessionState) { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(530)
            cursorBlinkOn = !cursorBlinkOn
        }
    }

    // Debounce resize by 85ms so rapid pinch-zoom or keyboard animations never flood PTY/ConPTY
    LaunchedEffect(termId, sessionState, pendingGrid) {
        val grid = pendingGrid ?: return@LaunchedEffect
        delay(85)
        if (grid.first != lastCols || grid.second != lastRows) {
            lastCols = grid.first
            lastRows = grid.second
            onGridResized(grid.first, grid.second)
        }
    }

    val fgPaint = remember(typeface) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            isSubpixelText = true
            fontFeatureSettings = "liga=0, clig=0"
        }
    }
    val bgPaint = remember { Paint().apply { style = Paint.Style.FILL } }
    val cursorColor = BastionColors.Bone.toArgb()

    val holder = remember {
        object {
            var glyphs = IntArray(0)
            var fg = IntArray(0)
            var bg = IntArray(0)
            val meta = IntArray(6)
            val run = CharArray(MAX_COLUMNS)
            val metrics = Paint.FontMetrics()
        }
    }

    var liveFontSp by remember { mutableFloatStateOf(fontSp) }
    LaunchedEffect(fontSp) { liveFontSp = fontSp }

    val selectLine by rememberUpdatedState(onSelectLine)
    val tapFocus by rememberUpdatedState(onTapFocus)
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(BastionColors.Void)
            .pointerInput(termId) {
                detectTapGestures(
                    onTap = { tapFocus() },
                    onLongPress = { point ->
                        val fm = holder.metrics
                        val height = (fm.descent - fm.ascent + fm.leading).coerceAtLeast(8f)
                        selectLine(currentScroll, ((point.y - 4f) / height).toInt().coerceAtLeast(0))
                    }
                )
            }
            .pointerInput(termId) {
                var remainder = 0f
                detectTransformGestures { _, pan, zoom, _ ->
                    if (zoom != 1f) {
                        val next = (liveFontSp * zoom).coerceIn(7.5f, 22f)
                        liveFontSp = next
                        onFontSpChange(next)
                    } else {
                        val metrics = holder.metrics
                        val rowHeight = (metrics.descent - metrics.ascent + metrics.leading).coerceAtLeast(8f)
                        remainder += pan.y / rowHeight
                        val lines = remainder.toInt()
                        if (lines != 0) {
                            remainder -= lines
                            updateScroll((currentScroll + lines).coerceIn(0, holder.meta[5]))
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
        val fm = holder.metrics
        fgPaint.getFontMetrics(fm)
        // A rounded advance would drift away from the cursor on long ASCII runs.
        val cellW = fgPaint.getRunAdvance("M", 0, 1, 0, 1, false, 1).coerceAtLeast(4f)
        val cellH = (fm.descent - fm.ascent + fm.leading).coerceAtLeast(8f)
        val baseline = -fm.ascent

        val padX = 8f
        val padY = 4f
        val cols = floor((size.width - padX * 2f) / cellW).toInt().coerceIn(24, MAX_COLUMNS)
        val rows = floor((size.height - padY * 2f) / cellH).toInt().coerceIn(6, 160)

        if (cols != pendingGrid?.first || rows != pendingGrid?.second) {
            pendingGrid = cols to rows
        }

        val need = max(96 * 36, max(cols * rows, lastCols * lastRows)) * 2
        if (holder.glyphs.size < need) {
            holder.glyphs = IntArray(need)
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
        if (scrollOffset > sbLen) updateScroll(sbLen)

        val nc = drawContext.canvas.nativeCanvas
        val drawRows = minOf(sRows, rows)
        val drawCols = minOf(sCols, cols)
        val glyphs = holder.glyphs
        val run = holder.run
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

            // Batch monospaced ASCII. Fallback fonts can be wider than one VT cell.
            c = 0
            while (c < drawCols) {
                val start = c++
                val glyph = glyphs[rowBase + start]
                if (glyph == ' '.code) continue
                val x = padX + start * cellW
                val color = fgArr[rowBase + start]
                fgPaint.color = color
                if (glyph in 33..126) {
                    run[0] = glyph.toChar()
                    while (c < drawCols && fgArr[rowBase + c] == color && glyphs[rowBase + c] in 33..126) {
                        run[c - start] = glyphs[rowBase + c].toChar()
                        c++
                    }
                    nc.drawText(run, 0, c - start, x, baseY, fgPaint)
                } else {
                    val count = Character.toChars(glyph, run, 0)
                    val width = fgPaint.getRunAdvance(run, 0, count, 0, count, false, count)
                    val save = nc.save()
                    nc.clipRect(x, topY, x + cellW, topY + cellH)
                    if (width > cellW) nc.scale(cellW / width, 1f, x, baseY)
                    nc.drawText(run, 0, count, x, baseY, fgPaint)
                    nc.restoreToCount(save)
                }
            }
        }

        // White cursor block with 2dp corners
        if (curVis && _blink && curRow in 0 until drawRows && curCol in 0 until drawCols) {
            bgPaint.color = cursorColor
            val cx = padX + curCol * cellW
            val cy = padY + curRow * cellH
            nc.drawRoundRect(cx, cy + cellH * 0.1f, cx + cellW * 0.85f, cy + cellH * 0.95f, 3f, 3f, bgPaint)
        }
    }
}
