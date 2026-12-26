package com.munmusic.app.library

import android.database.MatrixCursor
import android.provider.MediaStore.Audio.Media
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaStoreScannerTest {
    // Cố ý khác thứ tự lúc quét: readTracks phải tìm cột theo tên.
    private val columns = arrayOf(
        Media.DISPLAY_NAME, Media.RELATIVE_PATH, Media.DURATION, Media.TRACK,
        Media.ALBUM_ID, Media.ALBUM, Media.ARTIST, Media.TITLE, Media._ID,
        Media.DATE_MODIFIED, Media.SIZE,
    )

    private fun read(vararg rows: Map<String, Any?>): List<Track> {
        val usual = mapOf(
            Media.DISPLAY_NAME to "bai-01.mp3", Media.RELATIVE_PATH to "Music/", Media.DURATION to 1000L,
            Media.TRACK to 1, Media.ALBUM_ID to 5L, Media.ALBUM to "Show", Media.ARTIST to "Đen Vâu",
            Media.TITLE to "Lạc trôi", Media._ID to 42L,
            Media.DATE_MODIFIED to 1700L, Media.SIZE to 30L,
        )
        val cursor = MatrixCursor(columns)
        rows.forEach { row -> cursor.addRow(columns.map { (usual + row)[it] }) }
        return cursor.use(::readTracks)
    }

    @Test fun readsEveryField() = assertEquals(
        Track(
            id = 42, uri = "content://media/external/audio/media/42", title = "Lạc trôi", artist = "Đen Vâu",
            album = "Show", albumId = 5, trackNumber = 1, durationMs = 1000,
            relativePath = "Music/", displayName = "bai-01.mp3", fileVersion = "1700-30",
        ),
        read(emptyMap()).single(),
    )

    @Test fun blankTitleUsesFileNameWithoutExtension() {
        val tracks = read(
            mapOf(Media.TITLE to "", Media.DISPLAY_NAME to "Bài 1. mưa.flac"),
            mapOf(Media.TITLE to null, Media.DISPLAY_NAME to "khong-duoi"),
        )
        assertEquals(listOf("Bài 1. mưa", "khong-duoi"), tracks.map { it.title })
    }

    @Test fun unknownArtistAndBlankAlbumUseEnglishNames() {
        val track = read(mapOf(Media.ARTIST to "<unknown>", Media.ALBUM to "")).single()
        assertEquals("Unknown artist", track.artist)
        assertEquals("Unknown album", track.album)
    }

    @Test fun missingNumbersAndPathDoNotBreakTheScan() {
        val track = read(mapOf(Media.TRACK to null, Media.DURATION to null, Media.RELATIVE_PATH to null)).single()
        assertEquals(0, track.trackNumber)
        assertEquals(0L, track.durationMs)
        assertEquals("", track.relativePath)
    }

    @Test fun emptyCursorGivesNoTracks() = assertTrue(read().isEmpty())
}
