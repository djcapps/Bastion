package com.bastion.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** Use black for resting surfaces. Keep color for live status, artwork and user markers. */
object BastionColors {
    val Void = Color.Black
    val Hairline = Color(0xFF272D33)
    val ActionEdge = Color(0xFFACB6C0)
    val Selection = Color(0xFF10151B)
    val Steel400 = Color(0xFFAAB3BE)
    val Steel300 = Color(0xFFDCE2E8)
    val Bone = Color.White
    val StatusOnline = Color(0xFF63EDAC)
    val StatusWarn = Color(0xFFFFC26B)
    val StatusCritical = Color(0xFFFF7486)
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

// Material menus, dialogs and sheets all have independent color roles. Disable elevation tint.
internal val BastionDarkScheme = darkColorScheme(
    primary = BastionColors.Bone,
    onPrimary = BastionColors.Void,
    primaryContainer = BastionColors.Selection,
    onPrimaryContainer = BastionColors.Bone,
    secondary = BastionColors.Steel300,
    onSecondary = BastionColors.Void,
    secondaryContainer = BastionColors.Selection,
    onSecondaryContainer = BastionColors.Bone,
    tertiary = BastionColors.Steel300,
    onTertiary = BastionColors.Void,
    tertiaryContainer = BastionColors.Selection,
    onTertiaryContainer = BastionColors.Bone,
    background = BastionColors.Void,
    surface = BastionColors.Void,
    surfaceVariant = BastionColors.Void,
    surfaceTint = Color.Transparent,
    surfaceBright = BastionColors.Void,
    surfaceDim = BastionColors.Void,
    surfaceContainer = BastionColors.Void,
    surfaceContainerLowest = BastionColors.Void,
    surfaceContainerLow = BastionColors.Void,
    surfaceContainerHigh = BastionColors.Void,
    surfaceContainerHighest = BastionColors.Void,
    onBackground = BastionColors.Bone,
    onSurface = BastionColors.Bone,
    onSurfaceVariant = BastionColors.Steel300,
    outline = Color(0xFF555E67),
    outlineVariant = BastionColors.Hairline,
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
        content = { CompositionLocalProvider(LocalContentColor provides BastionColors.Bone, content = content) }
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

@Composable
fun BastionCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    padding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .blackGlass(edge = if (selected) GlassEdge.Active else GlassEdge.Panel)
            .padding(padding),
        content = content
    )
}

@Composable
fun BastionPill(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val textColor = when {
        destructive -> BastionColors.StatusCritical
        selected -> BastionColors.Bone
        else -> BastionColors.Steel300
    }
    Box(
        modifier = modifier
            .heightIn(min = 32.dp)
            .glassPill(selected, destructive)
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
            .border(1.dp, color.copy(alpha = .36f), BastionShapes.RadiusXs)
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
                HostStatus.CRIT -> drawRect(color = color)
            }
        }
        Text(text = word, style = BastionType.Badge, color = color)
    }
}
