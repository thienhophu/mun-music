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
    )

    private fun read(vararg rows: Map<String, Any?>): List<Track> {
        val usual = mapOf(
            Media.DISPLAY_NAME to "bai-01.mp3", Media.RELATIVE_PATH to "Music/", Media.DURATION to 1000L,
            Media.TRACK to 1, Media.ALBUM_ID to 5L, Media.ALBUM to "Show", Media.ARTIST to "Đen Vâu",
            Media.TITLE to "Lạc trôi", Media._ID to 42L,
        )
        val cursor = MatrixCursor(columns)
        rows.forEach { row -> cursor.addRow(columns.map { (usual + row)[it] }) }
        return readTracks(cursor)
    }

    @Test fun readsEveryField() = assertEquals(
        Track(
            id = 42, uri = "content://media/external/audio/media/42", title = "Lạc trôi", artist = "Đen Vâu",
            album = "Show", albumId = 5, trackNumber = 1, durationMs = 1000,
            relativePath = "Music/", displayName = "bai-01.mp3",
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

    @Test fun unknownArtistAndBlankAlbumUseVietnameseNames() {
        val track = read(mapOf(Media.ARTIST to "<unknown>", Media.ALBUM to "")).single()
        assertEquals("Nghệ sĩ không rõ", track.artist)
        assertEquals("Album không rõ", track.album)
    }

    @Test fun secondDiscComesAfterFirstDisc() {
        val tracks = read(mapOf(Media.TRACK to 2003, Media._ID to 1L), mapOf(Media.TRACK to 1012, Media._ID to 2L))
        assertEquals(listOf(1012, 2003), LibraryIndex(tracks).albums.single().tracks.map { it.trackNumber })
    }

    @Test fun missingNumbersAndPathDoNotBreakTheScan() {
        val track = read(mapOf(Media.TRACK to null, Media.DURATION to null, Media.RELATIVE_PATH to null)).single()
        assertEquals(0, track.trackNumber)
        assertEquals(0L, track.durationMs)
        assertEquals("", track.relativePath)
    }

    @Test fun emptyCursorGivesNoTracks() = assertTrue(read().isEmpty())
}
