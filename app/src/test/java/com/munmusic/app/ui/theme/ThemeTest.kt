package com.munmusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @Test
    fun primaryTextIsReadableOnBackground() = assertContrast(MunColors.TextPrimary, atLeast = 7.0)

    @Test
    fun secondaryTextIsReadableOnBackground() = assertContrast(MunColors.TextSecondary, atLeast = 4.5)

    @Test
    fun raisedSurfacesStandOutFromBothBackgrounds() {
        assertContrast(MunColors.Raised, atLeast = 1.2)
        assertContrast(MunColors.Raised, atLeast = 1.2, on = MunColors.Surface)
    }

    @Test
    fun seekBarAndThinLinesAreClearlyVisible() {
        assertContrast(MunColors.SeekTrack, atLeast = 3.0)
        assertContrast(MunColors.TextPrimary, atLeast = 3.0, on = MunColors.SeekTrack)
        assertContrast(munColorScheme.outlineVariant, atLeast = 1.8)
        assertContrast(munColorScheme.outlineVariant, atLeast = 1.7, on = MunColors.Surface)
    }

    @Test
    fun snackbarTextAndActionAreReadable() {
        assertContrast(munColorScheme.inverseOnSurface, atLeast = 4.5, on = munColorScheme.inverseSurface)
        assertContrast(munColorScheme.inversePrimary, atLeast = 4.5, on = munColorScheme.inverseSurface)
    }

    /** Không để sót màu tím mặc định của Material ở chỗ nào. */
    @Test
    fun noDefaultMaterialColorIsLeft() {
        val ours = munColorScheme
        val fixed = listOf(
            ours.inversePrimary, ours.primaryFixed, ours.primaryFixedDim, ours.onPrimaryFixed, ours.onPrimaryFixedVariant,
            ours.secondaryFixed, ours.secondaryFixedDim, ours.onSecondaryFixed, ours.onSecondaryFixedVariant,
            ours.tertiaryFixed, ours.tertiaryFixedDim, ours.onTertiaryFixed, ours.onTertiaryFixedVariant,
        )
        val palette = setOf(MunColors.Background, MunColors.Raised, MunColors.TextPrimary, MunColors.TextSecondary)
        assertTrue(palette.containsAll(fixed))
    }

    private fun assertContrast(color: Color, atLeast: Double, on: Color = MunColors.Background) {
        val ratio = ColorUtils.calculateContrast(color.toArgb(), on.toArgb())
        assertTrue("contrast $ratio < $atLeast", ratio >= atLeast)
    }
}
