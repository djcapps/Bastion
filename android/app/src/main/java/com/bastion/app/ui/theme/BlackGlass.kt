package com.bastion.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

// Keep the center of each control at OLED black. Put the reflection on its rim.
internal enum class GlassEdge(val rim: Brush, val reflection: Float) {
    Standard(Brush.linearGradient(listOf(Color(0xFF50565D), Color(0xFF22262A), Color(0xFF393E44))), .055f),
    Active(Brush.linearGradient(listOf(Color.White, Color(0xFF88939F), Color(0xFFCFD8E2))), .15f),
    Panel(Brush.linearGradient(listOf(Color(0xFF69727C), Color(0xFF24282D), Color(0xFF49515A))), .045f),
    Danger(Brush.linearGradient(listOf(Color(0xFFA84B58), Color(0xFF541822), Color(0xFF872E3A))), .04f),
    Disabled(Brush.linearGradient(listOf(BastionColors.Hairline, BastionColors.Hairline)), 0f)
}

internal fun Modifier.blackGlass(
    shape: Shape = BastionShapes.RadiusSm,
    edge: GlassEdge = GlassEdge.Standard
): Modifier = clip(shape)
    .background(BastionColors.Void)
    .drawWithCache {
        val depth = minOf(size.height * .34f, 10.dp.toPx())
        val shine = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = edge.reflection), Color.Transparent),
            endY = depth.coerceAtLeast(1f)
        )
        onDrawBehind { drawRect(shine, size = Size(size.width, depth)) }
    }
    .border(1.dp, edge.rim, shape)

internal fun Modifier.glassPill(selected: Boolean = false, destructive: Boolean = false) =
    blackGlass(BastionShapes.RadiusPill, when {
        destructive -> GlassEdge.Danger
        selected -> GlassEdge.Active
        else -> GlassEdge.Standard
    })

/** A single bright seam between black surfaces, without outlining the whole screen. */
internal fun Modifier.glassSeam(vertical: Boolean = false, atTop: Boolean = true): Modifier =
    background(BastionColors.Void).drawWithCache {
        val colors = listOf(Color(0xFF4C565F), Color(0xFF1E2329), Color(0xFF3E454D))
        val seam = if (vertical) Brush.verticalGradient(colors) else Brush.horizontalGradient(colors)
        val width = 1.dp.toPx()
        onDrawBehind {
            if (vertical) drawRect(seam, size = Size(width, size.height))
            else drawRect(seam, topLeft = androidx.compose.ui.geometry.Offset(0f, if (atTop) 0f else size.height - width),
                size = Size(size.width, width))
        }
    }

@Composable
internal fun GlassAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .blackGlass(edge = if (enabled) GlassEdge.Active else GlassEdge.Disabled),
        shape = BastionShapes.RadiusSm, elevation = null,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent,
            contentColor = BastionColors.Bone, disabledContainerColor = Color.Transparent,
            disabledContentColor = BastionColors.Steel400)
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(label, style = BastionType.Heading, color = LocalContentColor.current,
                modifier = Modifier.padding(horizontal = 22.dp))
            if (enabled) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp).align(Alignment.CenterEnd))
        }
    }
}

@Composable
internal fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismissRequest, title = title, text = text,
        confirmButton = confirmButton, dismissButton = dismissButton,
        modifier = Modifier.border(1.dp, GlassEdge.Panel.rim, BastionShapes.RadiusSm),
        shape = BastionShapes.RadiusSm, containerColor = BastionColors.Void, tonalElevation = 0.dp
    )
}

internal val glassBorder = BorderStroke(1.dp, GlassEdge.Panel.rim)
