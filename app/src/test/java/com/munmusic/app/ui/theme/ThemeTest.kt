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
    fun dividersStandOutFromBothBackgrounds() {
        assertContrast(MunColors.Raised, atLeast = 1.2)
        assertContrast(MunColors.Raised, atLeast = 1.2, on = MunColors.Surface)
    }

    private fun assertContrast(color: Color, atLeast: Double, on: Color = MunColors.Background) {
        val ratio = ColorUtils.calculateContrast(color.toArgb(), on.toArgb())
        assertTrue("contrast $ratio < $atLeast", ratio >= atLeast)
    }
}
