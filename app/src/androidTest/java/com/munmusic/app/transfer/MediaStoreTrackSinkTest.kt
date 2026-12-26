package com.munmusic.app.transfer

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore.Audio.Media
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.munmusic.app.library.MediaStoreScanner
import com.munmusic.app.library.Track
import com.munmusic.app.ui.CoverLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import kotlin.math.abs
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class MediaStoreTrackSinkTest {
    @get:Rule val music = TestMusic()

    private val sink get() = music.sink
    private val song = Random(1).nextBytes(200_000)
    private val scanner = MediaStoreScanner(music.resolver)

    private fun scan() = scanner.scan().filter { it.relativePath.startsWith(TestMusic.FOLDER) }

    @Test fun aFileIsHiddenUntilItIsCommitted() {
        val track = music.write("a.mp3", song)
        assertEquals(emptyList<Any>(), music.visible())
        assertEquals(emptyList<Track>(), scan())
        assertTrue(music.everything().single().pending)

        assertEquals("a.mp3", track.commit())
        val saved = music.visible().single()
        assertEquals("a.mp3", saved.name)
        assertEquals(TestMusic.FOLDER, saved.folder)
        assertArrayEquals(song, music.bytes(saved))
        assertEquals("a.mp3", scan().single().displayName)
    }

    @Test fun abortRemovesTheRowAndTheFile() {
        val track = music.write("a.mp3", song)
        val file = music.everything().single().file
        assertTrue(file.exists())
        track.abort()
        assertEquals(emptyList<Any>(), music.everything())
        assertFalse(file.exists())
    }

    @Test fun abortAfterAHalfWrittenFileRemovesIt() {
        val track = sink.create(parseUploadPath("a.flac")!!)
        track.output.write(song)
        val file = music.everything().single().file
        track.output.close()
        track.abort()
        assertFalse(file.exists())
        assertEquals(emptyList<Any>(), music.everything())
    }

    @Test fun sameNameTwiceKeepsBothFiles() {
        val other = Random(2).nextBytes(100_000)
        assertEquals("a.mp3", music.write("a.mp3", song).commit())
        val second = music.write("a.mp3", other).commit()
        assertNotEquals("a.mp3", second)
        val rows = music.visible().associateBy { it.name }
        assertEquals(setOf("a.mp3", second), rows.keys)
        assertArrayEquals(song, music.bytes(rows.getValue("a.mp3")))
        assertArrayEquals(other, music.bytes(rows.getValue(second)))
    }

    /** Bộ nhớ Android không phân biệt hoa thường, nên hai tên này cũng là trùng. */
    @Test fun namesThatDifferOnlyInCaseKeepBothFiles() {
        val other = Random(2).nextBytes(100_000)
        music.save("Song.mp3", song)
        val second = music.write("SONG.MP3", other).commit()
        val rows = music.visible()
        assertEquals(2, rows.size)
        assertArrayEquals(song, music.bytes(rows.single { it.name == "Song.mp3" }))
        assertArrayEquals(other, music.bytes(rows.single { it.name == second }))
    }

    @Test fun sameNameAtTheSameTimeKeepsBothFiles() {
        val other = Random(2).nextBytes(100_000)
        val first = music.write("a.mp3", song)
        val second = music.write("a.mp3", other)
        val names = listOf(first.commit(), second.commit())
        assertEquals(2, names.toSet().size)
        val rows = music.visible().associateBy { it.name }
        assertArrayEquals(song, music.bytes(rows.getValue(names[0])))
        assertArrayEquals(other, music.bytes(rows.getValue(names[1])))
    }

    @Test fun everyFormatKeepsItsName() {
        var count = 0
        for (extension in SUPPORTED_EXTENSIONS + listOf("MP3", "Flac")) {
            val name = "song ${++count}.$extension"
            assertEquals(name, music.write(name, song).commit())
        }
        assertEquals(SUPPORTED_EXTENSIONS.size + 2, scan().size)
    }

    /** Regex và BreakIterator của Android khác JDK trên PC, nên thử lại các tên khó ở đây. */
    @Test fun hardNamesAndFoldersAreKept() {
        val nfd = Normalizer.normalize("Đen Vâu/Trốn tìm (Ngày ấy)/Lộn xộn 3.mp3", Normalizer.Form.NFD)
        val folder = TestMusic.FOLDER
        fun save(path: String): Pair<String, String> {
            val name = music.write(path, song).commit()
            val row = music.visible().single { it.name == name }
            assertArrayEquals(song, music.bytes(row))
            return row.folder to row.name
        }
        assertEquals("${folder}Đen Vâu/Trốn tìm (Ngày ấy)/" to "Lộn xộn 3.mp3", save(nfd))
        assertEquals("${folder}AC_DC_/" to "What_ _Live_ 100% #1 & ' more.mp3", save("AC:DC?/What? <Live> 100% #1 & ' more.mp3"))
        assertEquals(folder to "Baby.mp3", save("../../...Baby.mp3"))

        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val (_, emoji) = save("${family.repeat(20)}.mp3")
        assertTrue(emoji.toByteArray().size in 150..200)
        // Không cắt giữa một chữ ghép.
        assertEquals("", emoji.removeSuffix(".mp3").replace(family, ""))
        assertEquals(emoji, parseUploadPath("${family.repeat(20)}.mp3")!!.fileName)

        val long = save("${"ệ".repeat(150)}.flac").second
        assertEquals("ệ".repeat(65) + ".flac", long)
        // Tên dài nhất vẫn lưu được bản thứ hai.
        assertNotEquals(long, music.write("${"ệ".repeat(150)}.flac", song).commit())
    }

    @Test fun aLargeFileIsSavedByteForByte() {
        val blocks = 1600
        val track = sink.create(parseUploadPath("big.wav")!!)
        track.output.use { out -> Random(7).let { random -> repeat(blocks) { out.write(random.nextBytes(65_536)) } } }
        track.commit()
        val expected = Random(7)
        music.resolver.openInputStream(music.visible().single().uri)!!.use { input ->
            val block = ByteArray(65_536)
            repeat(blocks) {
                var size = 0
                while (size < block.size) size += input.read(block, size, block.size - size).also { check(it > 0) }
                assertArrayEquals(expected.nextBytes(65_536), block)
            }
            assertEquals(-1, input.read())
        }
    }

    @Test fun freeSpaceCountsBytesOfFilesInProgress() {
        val size = 64 * 1024 * 1024
        val before = sink.freeBytes()
        val track = sink.create(parseUploadPath("big.wav")!!)
        repeat(size / 65_536) { track.output.write(ByteArray(65_536) { 1 }) }
        val used = before - sink.freeBytes()
        track.output.close()
        track.abort()
        // App khác cũng dùng bộ nhớ lúc đó, nên chỉ so gần đúng.
        assertTrue("used $used", abs(used - size) < 16 * 1024 * 1024)
    }

    @Test fun leftoversAreRemovedButNotTheFileBeingReceived() {
        val dead = music.newSink()
        music.write("left.mp3", song, dead)
        val leftover = music.everything().single().file
        music.save("saved.mp3", song)
        val current = sink.create(parseUploadPath("current.mp3")!!)
        current.output.write(song)

        sink.removeLeftovers()
        assertFalse(leftover.exists())
        assertEquals(setOf("saved.mp3" to false, "current.mp3" to true), music.everything().map { it.name to it.pending }.toSet())

        current.output.write(song)
        current.output.close()
        current.commit()
        assertArrayEquals(song + song, music.bytes(music.visible().single { it.name == "current.mp3" }))
    }

    @Test fun knowsWhenASavedFileWasDeleted() {
        val track = music.save("a.mp3", song)
        assertTrue(track.isStillSaved())
        assertTrue(music.visible().single().file.delete())
        assertFalse(track.isStillSaved())
    }

    @Test fun commitFailsWhenTheFileIsGone() {
        val track = music.write("a.mp3", song)
        music.resolver.delete(music.everything().single().uri, null, null)
        assertTrue(runCatching { track.commit() }.isFailure)
        runCatching { track.abort() }
        assertEquals(emptyList<Any>(), music.everything())
    }

    /** Đường mà thư viện dùng: ContentObserver báo, rồi quét. Không ai gọi làm mới. */
    @Test fun theLibraryHearsAboutASavedFile() = runBlocking {
        val change = async(Dispatchers.IO) { scanner.changes.first() }
        delay(300)
        assertFalse(change.isCompleted)
        music.save("tone.wav", wav(seconds = 2))
        withTimeout(5_000) { change.await() }
        val track = scan().single()
        assertEquals("tone", track.title)
        assertEquals(2_000L, track.durationMs)
    }

    @Test fun coverArtFollowsAReplacedFile() = runBlocking {
        val covers = CoverLoader(music.resolver)
        suspend fun colorOf(track: Track): Int? = covers.load(track.uri, 200, track.fileVersion)?.let {
            it.copy(Bitmap.Config.ARGB_8888, false).getPixel(it.width / 2, it.height / 2)
        }
        music.save("a.mp3", mp3(cover = null))
        val plain = scan().single()
        assertEquals(null, colorOf(plain))

        suspend fun replace(cover: Int, before: Track): Track {
            // DATE_MODIFIED tính theo giây.
            delay(1_100)
            val uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, before.id)
            music.resolver.openOutputStream(uri, "wt")!!.use { it.write(mp3(cover)) }
            return withTimeout(10_000) {
                while (scan().single().fileVersion == before.fileVersion) delay(100)
                scan().single()
            }
        }
        val red = replace(Color.RED, plain)
        assertEquals(plain.uri, red.uri)
        assertColor(Color.RED, colorOf(red))
        val blue = replace(Color.BLUE, red)
        assertEquals(plain.uri, blue.uri)
        assertColor(Color.BLUE, colorOf(blue))
    }

    private fun assertColor(expected: Int, actual: Int?) {
        val color = checkNotNull(actual) { "no cover" }
        val off = abs(Color.red(expected) - Color.red(color)) + abs(Color.green(expected) - Color.green(color)) +
            abs(Color.blue(expected) - Color.blue(color))
        assertTrue("got ${Integer.toHexString(color)}", off < 30)
    }

    /** Im lặng, 8 bit, 8000 Hz. */
    private fun wav(seconds: Int): ByteArray {
        val size = 8000 * seconds
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
            put("data".toByteArray()).putInt(size).put(ByteArray(size) { -128 })
        }.array()
    }

    /** Thẻ ID3v2.3 với ảnh một màu, theo sau là các khung MP3 im lặng 128 kbit/s. */
    private fun mp3(cover: Int?): ByteArray {
        val out = ByteArrayOutputStream()
        if (cover != null) {
            val picture = ByteArrayOutputStream()
            Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(cover) }
                .compress(Bitmap.CompressFormat.PNG, 100, picture)
            val body = byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + picture.toByteArray()
            val frame = "APIC".toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + byteArrayOf(0, 0) + body
            out.write("ID3".toByteArray() + byteArrayOf(3, 0, 0))
            for (shift in listOf(21, 14, 7, 0)) out.write(frame.size shr shift and 0x7F)
            out.write(frame)
        }
        val sound = ByteArray(417)
        byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00).copyInto(sound)
        repeat(100) { out.write(sound) }
        return out.toByteArray()
    }
}
