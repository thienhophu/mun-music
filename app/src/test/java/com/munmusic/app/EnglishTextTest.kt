package com.munmusic.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.text.Normalizer

/** Chữ của app bằng tiếng Anh. Comment vẫn viết tiếng Việt nên được bỏ ra trước khi quét. */
@RunWith(RobolectricTestRunner::class)
class EnglishTextTest {
    private val resources = RuntimeEnvironment.getApplication().resources

    private fun isVietnamese(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFD).any { it in '\u0300'..'\u036F' || it == 'đ' || it == 'Đ' }

    @Test fun stringResourcesAreEnglish() {
        val xml = File("src/main/res/values/strings.xml").readText().replace(Regex("<!--[\\s\\S]*?-->"), "")
        assertEquals(emptyList<String>(), xml.lines().filter(::isVietnamese))
    }

    @Test fun textInTheCodeIsEnglish() {
        // Comment và ký tự đơn cũng được khớp, để dấu nháy nằm trong chúng không bị hiểu là mở chuỗi.
        val token = Regex("""//[^\n]*|/\*[\s\S]*?\*/|'(?:\\.|[^'\\\n])+'|"(?:\\.|[^"\\\n])*"""")
        val sources = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertFalse(sources.isEmpty())
        val found = sources.flatMap { file ->
            token.findAll(file.readText()).map { it.value }
                .filter { it.startsWith('"') && isVietnamese(it) }
                .map { "${file.name}: $it" }
                .toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    /** Thư viện kèm theo chữ của nhiều thứ tiếng; máy đặt tiếng Việt thì chữ đó không được chen vào. */
    @Test @Config(qualifiers = "vi-rVN") fun textFromLibrariesIsEnglish() {
        assertEquals("On", resources.getString(androidx.compose.ui.R.string.state_on))
        assertEquals("Close sheet", resources.getString(androidx.compose.ui.R.string.close_sheet))
    }

    @Test fun songCountsUseTheRightPlural() {
        fun count(n: Int) = resources.getQuantityString(R.plurals.track_count, n, n)
        assertEquals("0 songs", count(0))
        assertEquals("1 song", count(1))
        assertEquals("2 songs", count(2))
    }

    @Test fun transferCountsUseTheRightPlural() {
        assertEquals("1 song received", resources.getQuantityString(R.plurals.transfer_saved, 1, 1))
        assertEquals("2 songs received", resources.getQuantityString(R.plurals.transfer_saved, 2, 2))
        assertEquals("1 file failed", resources.getQuantityString(R.plurals.transfer_failed_count, 1, 1))
        assertEquals("3 files failed", resources.getQuantityString(R.plurals.transfer_failed_count, 3, 3))
    }
}
