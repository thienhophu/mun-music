package com.munmusic.app.ui.player

import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.munmusic.app.ui.theme.MunColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ArtColorsTest {
    @Test fun textStaysReadableOnAnyCoverColor() {
        for (c in listOf(Color.WHITE, Color.YELLOW, Color.BLACK, Color.RED, Color.CYAN, Color.GRAY)) {
            val background = backgroundFrom(c)
            assertTrue(ColorUtils.calculateContrast(0xFFF2F2F2.toInt(), background) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(MunColors.TextSecondary.toArgb(), background) >= 4.5)
        }
    }

    @Test fun hueOfTheCoverIsKept() {
        val background = backgroundFrom(Color.RED)
        assertTrue(Color.red(background) > 60)
        assertEquals(0, Color.green(background))
    }

    @Test fun resultIsOpaque() = assertEquals(255, Color.alpha(backgroundFrom(0x40FF0000)))
}
