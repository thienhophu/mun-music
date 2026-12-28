package com.munmusic.app.collection

import androidx.room.Room
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.playback.track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CollectionRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), CollectionDb::class.java).build()
    private val a = track(1, "a")
    private val b = track(2, "b")
    private val c = track(3, "c")
    private val d = track(4, "d")
    private val library = MutableStateFlow(LibraryIndex(listOf(a, b, c, d)))
    private val repository = CollectionRepository(db, library)

    @After fun close() = db.close()

    private fun have(vararg tracks: Track) {
        library.value = LibraryIndex(tracks.toList())
    }

    private suspend fun playlist(vararg tracks: Track): Long {
        val id = repository.createPlaylist("Mix")
        tracks.forEach { repository.add(id, it) }
        return id
    }

    private suspend fun titles(id: Long) = repository.entriesOf(id).first().map { it.track.title }
    private suspend fun favorites() = repository.favorites.first().map { it.title }
    private suspend fun info() = repository.playlists.first()

    @Test fun contentsShowEveryPlaylistInOrder() = runBlocking {
        val mix = repository.createPlaylist("Mix")
        val empty = repository.createPlaylist("Âm nhạc")
        repository.addAll(mix, listOf(c, a, b))
        repository.addAll(mix, listOf(a))
        have(a, b)
        val shown = repository.contents().map { list -> Triple(list.id, list.name, list.entries.map { it.track.title }) }
        assertEquals(listOf(Triple(empty, "Âm nhạc", emptyList()), Triple(mix, "Mix", listOf("a", "b", "a"))), shown)
    }

    @Test fun entriesCanBeRemovedTogetherAndMovedToAPlace() = runBlocking {
        val mix = playlist(a, b, a, c, d)
        val other = playlist(a)
        val rows = repository.contents().first { it.id == mix }.entries.map { it.rowId }
        val foreign = repository.contents().first { it.id == other }.entries.single().rowId
        repository.removeEntries(mix, listOf(rows[2], rows[1], foreign, 999))
        assertEquals(listOf("a", "c", "d"), titles(mix))
        assertEquals(listOf("a"), titles(other))
        repository.moveEntryTo(mix, rows[4], 0)
        assertEquals(listOf("d", "a", "c"), titles(mix))
        repository.moveEntryTo(mix, rows[4], 9)
        repository.moveEntryTo(mix, 999, 0)
        assertEquals(listOf("d", "a", "c"), titles(mix))
    }

    @Test fun togglingAFavoriteTwiceLeavesNone() = runBlocking {
        repository.toggleFavorite(a)
        assertEquals(listOf("a"), favorites())
        repository.toggleFavorite(a)
        assertEquals(emptyList<String>(), favorites())
    }

    @Test fun favoritesShowNewestFirst() = runBlocking {
        listOf(b, a, c).forEach { repository.toggleFavorite(it) }
        assertEquals(listOf("c", "a", "b"), favorites())
        repository.toggleFavorite(b)
        repository.toggleFavorite(b)
        assertEquals(listOf("b", "c", "a"), favorites())
    }

    @Test fun quickRepeatedTogglesEndInTheRightState() = runBlocking {
        List(7) { async(Dispatchers.Default) { repository.toggleFavorite(a) } }.awaitAll()
        assertEquals(listOf("a"), favorites())
        List(7) { async(Dispatchers.Default) { repository.toggleFavorite(a) } }.awaitAll()
        assertEquals(emptyList<String>(), favorites())
    }

    @Test fun favoriteKeysIncludeSongsMissingFromTheLibrary() = runBlocking {
        repository.toggleFavorite(a)
        have(b)
        assertEquals(emptyList<String>(), favorites())
        assertEquals(setOf(a.key), repository.favoriteKeys.first())
        have(a, b)
        assertEquals(listOf("a"), favorites())
    }

    @Test fun playlistKeepsTheOrderSongsWereAdded() = runBlocking {
        val id = playlist(c, a, b)
        assertEquals(listOf("c", "a", "b"), titles(id))
        assertEquals(listOf(PlaylistInfo(id, "Mix", 3)), info())
    }

    @Test fun moveShiftsTheSongsInBetween() = runBlocking {
        val id = playlist(a, b, c)
        repository.move(id, 0, 2)
        assertEquals(listOf("b", "c", "a"), titles(id))
        repository.move(id, 2, 0)
        assertEquals(listOf("a", "b", "c"), titles(id))
    }

    @Test fun oneSongTwiceIsTwoRows() = runBlocking {
        val id = playlist(a, b, a)
        val rows = repository.entriesOf(id).first().map { it.rowId }
        assertEquals(3, rows.toSet().size)
        repository.remove(id, 2)
        assertEquals(listOf("a", "b"), titles(id))
        assertEquals(rows.take(2), repository.entriesOf(id).first().map { it.rowId })
    }

    @Test fun deletingAPlaylistDeletesItsRows() = runBlocking {
        val kept = playlist(a)
        val gone = playlist(a, b)
        repository.delete(gone)
        assertEquals(listOf(kept), info().map { it.id })
        assertEquals(emptyList<String>(), titles(gone))
        assertEquals(1, db.openHelper.readableDatabase.query("SELECT * FROM playlist_tracks").use { it.count })
    }

    @Test fun namesAreTrimmedAndBlankOnesRefused() = runBlocking {
        val id = repository.createPlaylist("  Road trip  ")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.createPlaylist(" \n\t ") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.rename(id, "   ") } }
        assertEquals(listOf("Road trip"), info().map { it.name })
        repository.rename(id, " Night ")
        assertEquals(listOf("Night"), info().map { it.name })
    }

    @Test fun playlistsSortByVietnameseNameAndMayShareOne() = runBlocking {
        val ids = listOf("Em", "Đêm", "an", "Dung", "Đêm").map { repository.createPlaylist(it) }
        assertEquals(listOf("an", "Dung", "Đêm", "Đêm", "Em"), info().map { it.name })
        assertEquals(listOf(ids[1], ids[4]), info().filter { it.name == "Đêm" }.map { it.id })
    }

    @Test fun missingSongsAreHiddenAndNotCountedUntilTheyReturn() = runBlocking {
        val id = playlist(a, b, c)
        have(a, c)
        assertEquals(listOf("a", "c"), titles(id))
        assertEquals(2, info().single().count)
        have(a, b, c)
        assertEquals(listOf("a", "b", "c"), titles(id))
        assertEquals(3, info().single().count)
    }

    @Test fun removeCountsOnlyTheVisibleSongs() = runBlocking {
        val id = playlist(a, b, c, d)
        have(a, c, d)
        repository.remove(id, 1)
        assertEquals(listOf("a", "d"), titles(id))
        have(a, b, c, d)
        assertEquals(listOf("a", "b", "d"), titles(id))
    }

    @Test fun moveLeavesAHiddenSongWhereItIs() = runBlocking {
        val id = playlist(a, b, c, d)
        have(a, c, d)
        repository.move(id, 0, 2)
        assertEquals(listOf("c", "d", "a"), titles(id))
        have(a, b, c, d)
        assertEquals(listOf("c", "b", "d", "a"), titles(id))
    }

    @Test fun aSongAddedWhileOthersAreHiddenGoesLast() = runBlocking {
        val id = playlist(a, b)
        have(a, c)
        repository.add(id, c)
        have(a, b, c)
        assertEquals(listOf("a", "b", "c"), titles(id))
    }

    @Test fun positionsOutOfRangeDoNothing() = runBlocking {
        val id = playlist(a, b, c)
        have(a, c)
        listOf(-1, 2, 99).forEach {
            repository.remove(id, it)
            repository.move(id, it, 0)
            repository.move(id, 0, it)
        }
        have(a, b, c)
        assertEquals(listOf("a", "b", "c"), titles(id))
    }

    @Test fun aNewPlaylistCanStartWithASong() = runBlocking {
        val id = repository.addToNewPlaylist(" Trip ", a)
        assertEquals(listOf(PlaylistInfo(id, "Trip", 1)), info())
        assertEquals(listOf("a"), titles(id))
    }

    @Test fun aNewPlaylistIsNotLeftBehindWhenAddingFails() = runBlocking {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON playlist_tracks BEGIN SELECT RAISE(ABORT, 'refused'); END",
        )
        assertThrows(Exception::class.java) { runBlocking { repository.addToNewPlaylist("Trip", a) } }
        assertEquals(emptyList<PlaylistInfo>(), info())
    }

    private suspend fun rowIds(id: Long) = repository.entriesOf(id).first().map { it.rowId }

    @Test fun removingByRowFollowsTheRowWhenTheListHasShifted() = runBlocking {
        have(b, c)
        val id = repository.createPlaylist("Mix")
        listOf(a, b, c).forEach { repository.add(id, it) }
        val chosen = rowIds(id)[0]
        // Quét lại sau khi menu đã mở: a quay lại, b không còn là bài đầu.
        have(a, b, c)
        repository.removeEntry(id, chosen)
        assertEquals(listOf("a", "c"), titles(id))
    }

    @Test fun movingByRowFollowsTheRowWhenTheListHasShifted() = runBlocking {
        val id = playlist(a, b, c)
        val chosen = rowIds(id)[2]
        have(b, c)
        repository.moveEntry(id, chosen, by = -1)
        assertEquals(listOf("c", "b"), titles(id))
    }

    @Test fun aRowThatIsGoneOrAtTheEndIsLeftAlone() = runBlocking {
        val id = playlist(a, b, c)
        val rows = rowIds(id)
        repository.moveEntry(id, rows[0], by = -1)
        repository.moveEntry(id, rows[2], by = 1)
        have(a, c)
        // Bài b đang ẩn nên không còn hàng để làm gì với nó.
        repository.removeEntry(id, rows[1])
        repository.moveEntry(id, rows[1], by = 1)
        repository.removeEntry(id, 999)
        have(a, b, c)
        assertEquals(listOf("a", "b", "c"), titles(id))
    }
}
