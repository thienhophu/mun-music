package com.munmusic.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class LibraryIndexTest {
    private fun track(
        title: String = "Bài hát",
        artist: String = "Ca sĩ",
        album: String = "Album",
        albumId: Long = 1,
        n: Int = 0,
        path: String = "Music/",
    ) = Track(
        id = 0, uri = "content://media/0", title = title, artist = artist, album = album,
        albumId = albumId, trackNumber = n, durationMs = 1000,
        relativePath = path, displayName = "$title.mp3",
    )

    private fun titles(tracks: List<Track>) = tracks.map { it.title }

    // Plain string order would put "Ánh" and "Đêm" after "Em".
    private val vietnameseOrder = listOf("An", "Ánh", "Bình", "Đêm", "Em")
    private val shuffled = listOf("Em", "Đêm", "An", "Bình", "Ánh")

    @Test fun searchIgnoresVietnameseMarks() {
        val index = LibraryIndex(listOf(track(artist = "Sơn Tùng M-TP"), track(artist = "Đen Vâu")))
        assertEquals(listOf("Sơn Tùng M-TP"), index.search("son tung").map { it.artist })
        assertEquals(listOf("Đen Vâu"), index.search("DEN VAU").map { it.artist })
    }

    @Test fun blankSearchReturnsNothing() = assertTrue(LibraryIndex(listOf(track())).search("  ").isEmpty())

    @Test fun albumTracksFollowTrackNumber() =
        assertEquals(
            listOf(1, 2, 10),
            LibraryIndex(listOf(track(n = 10), track(n = 1), track(n = 2))).albums.single().tracks.map { it.trackNumber },
        )

    @Test fun sameAlbumTitleWithDifferentIdsStaysSeparate() =
        assertEquals(2, LibraryIndex(listOf(track(albumId = 1), track(albumId = 2))).albums.size)

    @Test fun missingTagsUseFallback() {
        assertEquals("bai-01", cleanTag("<unknown>", "bai-01"))
        assertEquals("bai-01", cleanTag(null, "bai-01"))
    }

    @Test fun cleanTagTrimsAndRejectsBlankAndAnyCaseUnknown() {
        assertEquals("bai-01", cleanTag("", "bai-01"))
        assertEquals("bai-01", cleanTag("   ", "bai-01"))
        assertEquals("bai-01", cleanTag(" <UNKNOWN> ", "bai-01"))
        assertEquals("Đen Vâu", cleanTag("  Đen Vâu ", "bai-01"))
    }

    @Test fun decomposedAndComposedArtistAreOneArtist() {
        val names = listOf(Normalizer.Form.NFC, Normalizer.Form.NFD).map { Normalizer.normalize("Đen Vâu", it) }
        val index = LibraryIndex(names.map { track(artist = cleanTag(it, "?")) })
        assertEquals(listOf(Normalizer.normalize("Đen Vâu", Normalizer.Form.NFC)), index.artists.map { it.name })
    }

    @Test fun cleanTagComposesTheFallbackToo() =
        assertEquals("Bài", cleanTag(null, Normalizer.normalize("Bài", Normalizer.Form.NFD)))

    @Test fun searchWordsMayMatchDifferentFields() {
        val index = LibraryIndex(
            listOf(
                track(title = "Lạc trôi", artist = "Sơn Tùng M-TP", album = "m-tp M-TP"),
                track(title = "Nơi này có anh", artist = "Sơn Tùng M-TP"),
            ),
        )
        assertEquals(listOf("Lạc trôi"), titles(index.search("son tung lac troi")))
        assertEquals(listOf("Lạc trôi"), titles(index.search("  troi   m-tp  tung ")))
        assertTrue(index.search("son tung bolero").isEmpty())
    }

    @Test fun searchFindsAlbum() =
        assertEquals(1, LibraryIndex(listOf(track(album = "Đánh đổi"), track())).search("danh doi").size)

    @Test fun searchWordDoesNotSpanTwoFields() =
        assertTrue(LibraryIndex(listOf(track(title = "Mưa", artist = "Hạ"))).search("muaha").isEmpty())

    @Test fun searchMatchesDecomposedText() {
        fun nfd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        val index = LibraryIndex(listOf(track(title = nfd("Đường một chiều"))))
        assertEquals(1, index.search("duong mot chieu").size)
        assertEquals(1, index.search("Đường").size)
        assertEquals(1, LibraryIndex(listOf(track(title = "Đường"))).search(nfd("đường")).size)
    }

    @Test fun unnumberedAlbumTracksComeLastSortedByTitle() {
        val index = LibraryIndex(
            listOf(
                track(title = "Em", n = 0),
                track(title = "Zeta", n = 2),
                track(title = "Ánh", n = 0),
                track(title = "Đêm", n = 1),
                track(title = "Bình", n = 1),
            ),
        )
        assertEquals(listOf("Bình", "Đêm", "Zeta", "Ánh", "Em"), titles(index.albums.single().tracks))
    }

    @Test fun albumWithDifferentArtistsShowsManyArtists() {
        val index = LibraryIndex(listOf(track(artist = "Đen Vâu"), track(artist = "Sơn Tùng M-TP")))
        assertEquals("Nhiều nghệ sĩ", index.albums.single().artist)
    }

    @Test fun albumWithOneArtistKeepsItsIdAndNames() {
        val album = LibraryIndex(
            listOf(track(artist = "Đen Vâu", album = "Show", albumId = 7), track(artist = "Đen Vâu", album = "Show", albumId = 7)),
        ).albums.single()
        assertEquals(listOf(7L, "Show", "Đen Vâu"), listOf(album.id, album.title, album.artist))
    }

    @Test fun artistAndFolderTracksSortByVietnameseTitle() {
        val index = LibraryIndex(shuffled.map { track(title = it) })
        assertEquals(vietnameseOrder, titles(index.artists.single().tracks))
        assertEquals(vietnameseOrder, titles(index.folders.single().tracks))
        assertEquals(vietnameseOrder, titles(index.tracks))
        assertEquals(vietnameseOrder, titles(index.search("ca si")))
    }

    @Test fun groupNamesSortInVietnameseOrder() {
        val index = LibraryIndex(
            shuffled.mapIndexed { i, name -> track(artist = name, album = name, albumId = i.toLong(), path = "$name/") },
        )
        assertEquals(vietnameseOrder, index.albums.map { it.title })
        assertEquals(vietnameseOrder, index.artists.map { it.name })
        assertEquals(vietnameseOrder.map { "$it/" }, index.folders.map { it.path })
    }

    @Test fun keyJoinsFolderAndFileName() =
        assertEquals("Music/MunMusic/Lạc trôi.mp3", track(title = "Lạc trôi", path = "Music/MunMusic/").key)

    @Test fun emptyLibraryHasNoGroups() {
        val index = LibraryIndex(emptyList())
        assertTrue(index.tracks.isEmpty() && index.albums.isEmpty() && index.artists.isEmpty() && index.folders.isEmpty())
        assertTrue(index.search("a").isEmpty())
    }
}
