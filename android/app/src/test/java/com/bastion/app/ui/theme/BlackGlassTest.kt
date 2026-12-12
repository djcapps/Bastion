package com.bastion.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackGlassTest {
    @Test fun restingSurfacesStayTrueBlackAtEveryElevation() {
        with(BastionDarkScheme) {
            listOf(background, surface, surfaceVariant, surfaceBright, surfaceDim,
                surfaceContainerLowest, surfaceContainerLow, surfaceContainer,
                surfaceContainerHigh, surfaceContainerHighest).forEach { color ->
                assertEquals(Color.Black, color)
            }
            assertEquals(0f, surfaceTint.alpha, 0f)
        }
    }

    @Test fun textAndStatusRemainReadableOnGlass() {
        with(BastionColors) {
            assertEquals(Color.White, Bone)
            listOf(Bone, Steel300, Steel400, StatusOnline, StatusWarn, StatusCritical).forEach { ink ->
                listOf(Void, Selection).forEach { bg ->
                    assertTrue((ink.luminance() + .05f) / (bg.luminance() + .05f) >= 4.5f)
                }
            }
        }
    }
}
