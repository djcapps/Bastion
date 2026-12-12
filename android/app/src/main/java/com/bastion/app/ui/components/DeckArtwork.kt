package com.bastion.app.ui.components

import android.database.ContentObserver
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.bastion.app.data.RenderStyle
import kotlin.math.min

@Composable
fun systemMotionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun enabled() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var motion by remember(resolver) { mutableStateOf(enabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { motion = enabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        motion = enabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return motion
}

@Composable
fun DeckMark(style: RenderStyle, modifier: Modifier, custom: String? = null, wordmark: Boolean = false) {
    val context = LocalContext.current
    val name = if (wordmark) "wordmark" else "mark"
    val text = remember(style, custom, wordmark) {
        custom ?: context.assets.open("marks/" + name + "_" + style.name.lowercase() + ".txt")
            .bufferedReader().use { it.readText() }
    }
    GlyphMark(text, modifier, if (custom != null) "Custom host mark" else "Bastion " + name)
}

@Composable
internal fun GlyphMark(text: String, modifier: Modifier, description: String, generatedLogo: Boolean = false, tint: Color? = null) {
    val context = LocalContext.current
    val lines = remember(text) { text.trimEnd('\n', '\r').lines() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = AtlasCache.typeface(context)
        color = android.graphics.Color.rgb(242, 244, 248)
        fontFeatureSettings = "liga=0, clig=0"
    } }
    Canvas(modifier.semantics { contentDescription = description }) {
        val cols = lines.maxOfOrNull { it.length }?.coerceAtLeast(1) ?: 1
        val cell = min(size.width / cols, size.height / (lines.size * 2f))
        if (cell <= 0) return@Canvas
        // Generated OS marks use the same Cascadia Mono cell metrics as the offline glyph matcher.
        val rowHeight = 2f * cell
        paint.textSize = if (generatedLogo) 2.16f * cell else rowHeight
        paint.textScaleX = 1f
        paint.textScaleX = cell / paint.getRunAdvance("M", 0, 1, 0, 1, false, 1).coerceAtLeast(.01f)
        val left = (size.width - cols * cell) / 2
        val top = (size.height - lines.size * rowHeight) / 2
        val baseline = top + if (generatedLogo) .82f * rowHeight else -paint.ascent()
        lines.forEachIndexed { row, line ->
            val y = baseline + row * rowHeight
            if (tint == null) {
                drawContext.canvas.nativeCanvas.drawText(line, left, y, paint)
            } else {
                // Draw fixed cells so rounded font advances cannot clip the last column on a Fold.
                val light = .35f * (1f - row.toFloat() / lines.lastIndex.coerceAtLeast(1))
                paint.color = lerp(tint, Color.White, light).toArgb()
                line.forEachIndexed { col, ch ->
                    if (ch != ' ') drawContext.canvas.nativeCanvas.drawText(line, col, col + 1, left + col * cell, y, paint)
                }
            }
        }
    }
}
