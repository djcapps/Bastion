package com.bastion.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bastion.app.R
import com.bastion.app.data.HostStatus

/**
 * Pure Black Glass OLED palette matching DJ's Fold 8 Black Glass aesthetic.
 * Zero blue/purple hue in UI chrome: Void (#000000) -> Smoked Glass (#0B0C0E / #14161A)
 * with brushed-steel hairlines (#262A30 inactive, #78808C active) and Bone (#F2F4F8) ink.
 * Sharp architectural corners (2dp / 4dp); pills only use 999dp.
 */
object BastionColors {
    val Void = Color(0xFF000000)
    val Obsidian100 = Color(0xFF0B0C0E)
    val Obsidian200 = Color(0xFF14161A)
    val Hairline = Color(0xFF262A30)
    val Steel400 = Color(0xFF8E959E)
    val Steel300 = Color(0xFFBCC2CA)
    val Bone = Color(0xFFF2F4F8)
    // Pure monochrome Black Glass active tokens (zero blue/violet wash on UI surfaces)
    val Violet600 = Color(0xFF78808C)   // Brushed steel selected border
    val Violet400 = Color(0xFFDCE1E8)   // Crisp bone-steel cursor & primary action fill
    val VioletWash = Color(0xFF1A1D22)  // Smoked dark glass selected pill fill
    val OnViolet = Color(0xFF000000)
    val Oxblood700 = Color(0xFF3E1F25)
    val Oxblood500 = Color(0xFF8A424D)
    val StatusOnline = Color(0xFF67C587)
    val StatusWarn = Color(0xFFE5A94C)
    val StatusCritical = Color(0xFFE06C75)
}

object BastionShapes {
    val RadiusXs = RoundedCornerShape(2.dp)
    val RadiusSm = RoundedCornerShape(4.dp)
    val RadiusPill = RoundedCornerShape(999.dp)
}

val SpaceGroteskFamily = FontFamily(
    Font(R.font.space_grotesk_regular, FontWeight.Normal),
    Font(R.font.space_grotesk_regular, FontWeight.Medium)
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_regular, FontWeight.Medium),
    Font(R.font.jetbrains_mono_regular, FontWeight.SemiBold)
)

object BastionType {
    val Display = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp,
        color = BastionColors.Bone
    )
    val Title = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = BastionColors.Bone
    )
    val Heading = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = BastionColors.Bone
    )
    val Body = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = BastionColors.Steel300
    )
    val Label = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = BastionColors.Bone
    )
    val Overline = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 1.4.sp,
        color = BastionColors.Steel400
    )
    val Readout = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        color = BastionColors.Bone
    )
    val Term = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = BastionColors.Bone
    )
    val TermSm = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = BastionColors.Steel400
    )
    val Badge = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.8.sp
    )
}

private val BastionDarkScheme = darkColorScheme(
    primary = BastionColors.Violet400,
    onPrimary = BastionColors.OnViolet,
    secondary = BastionColors.Steel300,
    background = BastionColors.Void,
    surface = BastionColors.Obsidian100,
    surfaceVariant = BastionColors.Obsidian200,
    onBackground = BastionColors.Bone,
    onSurface = BastionColors.Bone,
    onSurfaceVariant = BastionColors.Steel300,
    outline = BastionColors.Hairline,
    error = BastionColors.StatusCritical
)

@Composable
fun BastionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BastionDarkScheme,
        typography = Typography(
            displayLarge = BastionType.Display,
            titleLarge = BastionType.Title,
            titleMedium = BastionType.Heading,
            bodyMedium = BastionType.Body,
            labelMedium = BastionType.Label
        ),
        content = content
    )
}

/**
 * Brand Kit Lockup: exact vector mark + custom 45-deg chamfered BASTION wordmark.
 */
@Composable
fun BastionLockup(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_bastion_mark),
            contentDescription = "Bastion",
            modifier = Modifier.size(20.dp)
        )
        Image(
            painter = painterResource(id = R.drawable.ic_bastion_wordmark),
            contentDescription = "BASTION",
            modifier = Modifier.height(14.dp)
        )
    }
}

/**
 * Brand Kit Card: Obsidian100 surface + 1dp Hairline border + 4dp RadiusSm. Zero shadows.
 */
@Composable
fun BastionCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    padding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val borderColor = if (selected) BastionColors.Violet600 else BastionColors.Hairline
    Column(
        modifier = modifier
            .clip(BastionShapes.RadiusSm)
            .background(BastionColors.Obsidian100)
            .border(1.dp, borderColor, BastionShapes.RadiusSm)
            .padding(padding),
        content = content
    )
}

/**
 * Brand Kit Pill: RadiusPill, VioletWash + Violet600 edge when selected, Obsidian100 + Hairline otherwise.
 */
@Composable
fun BastionPill(
    label: String,
    selected: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = when {
        destructive -> BastionColors.Oxblood700
        selected -> BastionColors.VioletWash
        else -> Color.Transparent
    }
    val border = when {
        destructive -> BastionColors.Oxblood500
        selected -> BastionColors.Violet600
        else -> BastionColors.Hairline
    }
    val textColor = when {
        destructive || selected -> BastionColors.Bone
        else -> BastionColors.Steel300
    }
    Box(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(BastionShapes.RadiusPill)
            .background(bg)
            .border(1.dp, border, BastionShapes.RadiusPill)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = BastionType.Label,
            color = textColor,
            maxLines = 1
        )
    }
}

/**
 * Brand Kit StatusBadge: ALWAYS pairs word with distinct geometric glyph shape
 * (round ONLINE, triangle WARN, square CRIT, hollow circle OFFLINE) per contrast spec.
 */
@Composable
fun StatusBadge(
    status: HostStatus,
    modifier: Modifier = Modifier
) {
    val (word, color) = when (status) {
        HostStatus.ONLINE -> "ONLINE" to BastionColors.StatusOnline
        HostStatus.WARN -> "WARN" to BastionColors.StatusWarn
        HostStatus.CRIT -> "CRIT" to BastionColors.StatusCritical
        HostStatus.OFFLINE -> "OFFLINE" to BastionColors.Steel400
    }
    Row(
        modifier = modifier
            .clip(BastionShapes.RadiusXs)
            .border(1.dp, BastionColors.Hairline, BastionShapes.RadiusXs)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Canvas(modifier = Modifier.size(7.dp)) {
            when (status) {
                HostStatus.ONLINE -> drawCircle(color = color, radius = size.minDimension / 2f)
                HostStatus.OFFLINE -> drawCircle(
                    color = color,
                    radius = size.minDimension / 2f,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.4f)
                )
                HostStatus.WARN -> {
                    val path = Path().apply {
                        moveTo(size.width / 2f, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(path, color = color)
                }
                HostStatus.CRIT -> drawRect(color = color, topLeft = Offset.Zero, size = Size(size.width, size.height))
            }
        }
        Text(text = word, style = BastionType.Badge, color = color)
    }
}
