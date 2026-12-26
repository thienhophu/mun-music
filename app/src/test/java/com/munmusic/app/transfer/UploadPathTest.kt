package com.munmusic.app.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.text.Normalizer.Form.NFC
import java.text.Normalizer.Form.NFD

class UploadPathTest {
    private fun name(raw: String) = parseUploadPath(raw)?.fileName
    private fun folders(raw: String) = parseUploadPath(raw)?.folders

    @Test fun keepsFoldersAndName() {
        assertEquals(UploadPath(listOf("Album"), "bài 1.flac", "flac"), parseUploadPath("Album/bài 1.flac"))
        assertEquals(UploadPath(emptyList(), "a.mp3", "mp3"), parseUploadPath("a.mp3"))
    }

    @Test fun cannotLeaveTheMusicFolder() {
        val inEtc = UploadPath(listOf("etc"), "a.mp3", "mp3")
        assertEquals(inEtc, parseUploadPath("../../etc/a.mp3"))
        assertEquals(inEtc, parseUploadPath("..\\..\\etc\\a.mp3"))
        assertEquals(inEtc, parseUploadPath("/etc//./a.mp3"))
        assertEquals(inEtc, parseUploadPath(" .. /.\u202E./.../etc/a.mp3"))
        assertEquals(listOf("C_", "x"), folders("C:\\x\\a.mp3"))
    }

    @Test fun theLastSegmentIsTheFile() {
        assertNull(parseUploadPath("a.mp3/"))
        assertNull(parseUploadPath("a.mp3/.."))
    }

    @Test fun replacesCharactersThatFileSystemsRefuse() {
        assertEquals("a_b_.mp3", name("a:b?.mp3"))
        assertEquals("_______.mp3", name("*\"<>|\u0000\n.mp3"))
        assertEquals("a_b.mp3", name("a\u007Fb.mp3"))
        assertEquals("a_b.mp3", name("a\u2028b.mp3"))
        assertEquals("a_b.mp3", name("a\uD800b.mp3"))
    }

    @Test fun removesCharactersThatReverseTheText() {
        assertEquals("song3pm.mp3", name("song\u202E3pm.mp3"))
        assertEquals("ab.mp3", name("\u2066a\u2069\u200F\u061Cb.mp3"))
        // Đuôi thật vẫn phải là đuôi nhạc sau khi bỏ ký tự đảo chiều.
        assertNull(parseUploadPath("song\u202E3pm.exe"))
    }

    @Test fun trimsDotsAndSpaces() {
        assertEquals(UploadPath(listOf("Album"), "a.mp3", "mp3"), parseUploadPath(" .Album. / ..a . .mp3 . "))
    }

    @Test fun percentSignsAreNotDecodedAgain() {
        assertEquals(UploadPath(emptyList(), "%2e%2e%2f100%.mp3", "mp3"), parseUploadPath("%2e%2e%2f100%.mp3"))
    }

    @Test fun deviceNamesOfWindowsAreMadeHarmless() {
        assertEquals("CON_.mp3", name("CON.mp3"))
        assertEquals("nul_.live.mp3", name("nul.live.mp3"))
        assertEquals(listOf("aux_", "COM1_", "Console"), folders("aux/COM1/Console/a.mp3"))
    }

    @Test fun storesNamesInNfc() {
        assertEquals("Đường.MP3", name(Normalizer.normalize("Đường.MP3", NFD)))
        assertEquals(listOf("Nhạc Việt"), folders(Normalizer.normalize("Nhạc Việt/a.mp3", NFD)))
    }

    @Test fun acceptsOnlyMusic() {
        for (ext in listOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")) {
            assertEquals(ext, parseUploadPath("a.${ext.uppercase()}")?.extension)
        }
        for (raw in listOf("cover.jpg", ".mp3", "mp3", "", "/", "..", "a.mp3.exe", "a.", " . .mp3", "Album/.mp3")) {
            assertNull(raw, parseUploadPath(raw))
        }
    }

    @Test fun longNamesKeepTheirExtension() {
        val ascii = name("a".repeat(400) + ".flac")!!
        assertEquals("a".repeat(195) + ".flac", ascii)

        val vietnamese = name("ệ".repeat(400) + ".mp3")!!
        assertTrue(vietnamese.toByteArray().size in 195..200)
        assertEquals("ệ".repeat(65) + ".mp3", vietnamese)
        assertEquals(vietnamese, Normalizer.normalize(vietnamese, NFC))
    }

    @Test fun truncationNeverSplitsACharacter() {
        val emoji = name("a" + "🎵".repeat(100) + ".mp3")!!
        assertEquals("a" + "🎵".repeat(48) + ".mp3", emoji)
        // x + dấu rời không có dạng ghép sẵn: 3 byte một chữ.
        val marked = name("x\u0301".repeat(200) + ".mp3")!!
        assertEquals("x\u0301".repeat(65) + ".mp3", marked)
        // Một chữ dài hơn cả giới hạn vẫn ra được tên.
        assertTrue(name("x" + "\u0301".repeat(300) + ".mp3")!!.toByteArray().size <= 200)
    }

    @Test fun truncationLeavesNoTrailingSpaceOrDot() {
        assertEquals("a".repeat(195) + ".mp3", name("a".repeat(195) + " bbbb.mp3"))
        assertEquals(listOf("a".repeat(199)), folders("a".repeat(199) + ".bbb/x.mp3"))
    }

    @Test fun veryDeepFoldersAreCapped() {
        val path = parseUploadPath((1..500).joinToString("/") { "d$it" } + "/a.mp3")!!
        assertEquals((1..8).map { "d$it" }, path.folders)
        assertEquals("a.mp3", path.fileName)
    }
}
