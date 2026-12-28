package com.munmusic.app.playback

import android.Manifest
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.room.Room
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CarLibraryTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, CollectionDb::class.java).build()

    private val a = song(1, "A")
    private val b = song(2, "B", folder = "Music/Rock & roll/100%/")
    private val c = song(3, "C", folder = "")
    private val sonTung = song(4, "Lạc trôi", artist = "Sơn Tùng M-TP")
    private val index = MutableStateFlow(LibraryIndex(listOf(a, b, c, sonTung)))
    private val collection = CollectionRepository(db, index, retryDelaysMs = List(20) { 200L })
    private val lyrics = MutableStateFlow<LyricScreen>(LyricScreen.Idle)
    private val car = carLibrary()

    private fun carLibrary(waitMs: Long = 5_000, library: suspend () -> LibraryIndex = { index.value }) =
        CarLibrary(library, collection, context, index, waitMs, lyrics)

    private fun song(id: Long, title: String, artist: String = "Artist", folder: String = "Music/") =
        track(id, title).copy(artist = artist, relativePath = folder, fileVersion = "1-$id")

    @Before fun allowMusic() = shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)

    @After fun close() = db.close()

    private suspend fun playlist(name: String, vararg tracks: Track): Long =
        collection.createPlaylist(name).also { id -> tracks.forEach { collection.add(id, it) } }

    private suspend fun rows(parentId: String) = checkNotNull(car.children(parentId)) { "no list $parentId" }
    private fun List<MediaItem>.titles() = map { it.mediaMetadata.title.toString() }
    private fun MediaItem.browsable() = mediaMetadata.isBrowsable == true
    private fun MediaItem.playable() = mediaMetadata.isPlayable == true
    private fun CarQueue.start() = tracks[startIndex]

    @Test fun rootHasFourTabsThatOpenAndDoNotPlay() = runBlocking {
        val tabs = rows("root")
        assertEquals(listOf("songs", "playlists", "folders", "lyrics"), tabs.map { it.mediaId })
        assertEquals(listOf("Songs", "Playlists", "Folders", "Lyrics"), tabs.titles())
        assertTrue(tabs.all { it.browsable() && !it.playable() && it.mediaMetadata.artworkUri != null })
    }

    @Test fun songsPlayAndCarryTheirCover() = runBlocking {
        val songs = rows("songs")
        assertEquals(listOf("A", "B", "C", "Lạc trôi"), songs.titles())
        assertEquals("songs/track/1", songs[0].mediaId)
        assertEquals("Artist", songs[0].mediaMetadata.artist)
        assertTrue(songs.all { it.playable() && !it.browsable() })
        assertEquals(artUri(a), songs[0].mediaMetadata.artworkUri)
        assertNotEquals("a changed file has another address", artUri(a), artUri(a.copy(fileVersion = "2-1")))
    }

    @Test fun pickingASongQueuesTheWholeListItIsIn() = runBlocking {
        val id = playlist("Mix", c, a, b)
        val queue = car.queueFor("playlist/$id/track/1")!!
        assertEquals(listOf(c, a, b), queue.tracks)
        assertEquals(1, queue.startIndex)
        assertEquals(CarQueue(index.value.tracks, 2), car.queueFor("songs/track/3"))
        collection.toggleFavorite(b)
        assertEquals(CarQueue(listOf(b), 0), car.queueFor("favorites/track/2"))
        assertNull("not in this list", car.queueFor("favorites/track/1"))
    }

    @Test fun everyRowLeadsBackToItsOwnSong() = runBlocking {
        val id = playlist("Mix", a, b, a, c)
        val rows = rows("playlist/$id")
        assertEquals("ids are unique", 4, rows.map { it.mediaId }.toSet().size)
        assertEquals(listOf(0, 1, 2, 3), rows.map { car.queueFor(it.mediaId)!!.startIndex })
        collection.move(id, 0, 3)
        assertEquals("the row follows its copy", 3, car.queueFor(rows[0].mediaId)!!.startIndex)
        collection.remove(id, 3)
        assertEquals("a removed copy falls back to the other one", a, car.queueFor(rows[0].mediaId)!!.start())
        for (parent in listOf("songs", "folders").flatMap { rows(it) }.filter { it.browsable() }) {
            for (row in rows(parent.mediaId)) assertEquals(row.mediaId, car.item(row.mediaId)?.mediaId)
        }
    }

    @Test fun foldersWithAnyNameOpen() = runBlocking {
        val folders = rows("folders")
        assertEquals(listOf("Root folder", "Music", "100%"), folders.titles())
        assertEquals(listOf("1 song", "2 songs", "1 song"), folders.map { it.mediaMetadata.subtitle.toString().substringBefore(" ·") })
        assertEquals(listOf(listOf("C"), listOf("A", "Lạc trôi"), listOf("B")), folders.map { rows(it.mediaId).titles() })
        assertEquals(CarQueue(listOf(b), 0), car.queueFor(rows(folders[2].mediaId)[0].mediaId))
    }

    @Test fun playlistsShowNameAndCount() = runBlocking {
        val one = playlist("Một", a)
        val none = playlist("Trống")
        val rows = rows("playlists")
        assertEquals(listOf("favorites", "playlist/$one", "playlist/$none"), rows.map { it.mediaId })
        assertEquals("Favorites", rows.titles().first())
        assertEquals(listOf("0 songs", "1 song", "0 songs"), rows.map { it.mediaMetadata.subtitle.toString() })
        assertEquals("an empty playlist opens", emptyList<MediaItem>(), car.children("playlist/$none"))
    }

    @Test fun searchIgnoresAccentsAndBlankMeansEverything() = runBlocking {
        assertEquals(CarQueue(listOf(sonTung), 0), car.queueForSearch("son tung"))
        assertEquals(CarQueue(index.value.tracks, 0), car.queueForSearch(""))
        assertEquals(index.value.tracks, car.queueForSearch("  \n")?.tracks)
        assertNull(car.queueForSearch("no such song"))
        val found = car.searchResults("artist")!!
        assertEquals(3, car.searchCount("artist"))
        assertEquals(listOf("A", "B", "C"), found.titles())
        assertEquals(CarQueue(listOf(a, b, c), 1), car.queueFor(found[1].mediaId))
        assertEquals(0, car.searchCount("no such song"))
    }

    @Test fun aHugeQueryStaysSmall() = runBlocking {
        val ids = car.searchResults(" ".repeat(500_000) + "x".repeat(500_000)).orEmpty()
        assertEquals(emptyList<MediaItem>(), ids)
        assertTrue(car.searchResults("a " + " ".repeat(500_000))!!.all { it.mediaId.length < 2_000 })
    }

    @Test fun malformedIdsAreRefused() = runBlocking {
        val id = playlist("Mix", a)
        for (bad in listOf(
            "", "rác", "/", "//", "playlist", "playlist/", "playlist/999", "playlist/x", "playlist/$id/", "folder",
            "folder/Nope%2F", "folder/%", "folder/%E0%A4%A", "folder/Music/", "track/1", "songs/", "songs/track/1",
            "search/a", "playlist/99999999999999999999", "root/songs", "x".repeat(300_000),
        )) {
            assertNull(bad.take(40), car.children(bad))
            assertNull(bad.take(40), if (bad == "songs/track/1") null else car.queueFor(bad))
        }
        for (bad in listOf(
            "songs/track/", "songs/track/x", "songs/track/99", "songs/track/1/2", "songs/track/1/track/1",
            "playlist/999/track/1", "playlist/$id/track/1/x", "playlist/$id/track/1/2/3", "playlists/track/1",
            "root/track/1", "/track/1", "1", "root", "songs",
        )) {
            assertNull(bad, car.queueFor(bad))
            if (bad !in listOf("root", "songs")) assertNull(bad, car.item(bad))
        }
        assertNull(car.children("songs", page = -1, pageSize = 10))
        assertNull(car.children("songs", page = 0, pageSize = 0))
        assertEquals(emptyList<MediaItem>(), car.children("songs", page = Int.MAX_VALUE, pageSize = Int.MAX_VALUE))
    }

    @Test fun containersCanBeAskedForByThemselves() = runBlocking {
        val id = playlist("Mix", a)
        for (parent in listOf("root", "playlists", "folders")) {
            for (row in rows(parent)) {
                val item = car.item(row.mediaId)!!
                assertEquals(row.mediaId, item.mediaId)
                assertEquals(row.mediaMetadata.title, item.mediaMetadata.title)
                assertTrue(item.browsable())
            }
        }
        assertEquals("root", car.item("root")?.mediaId)
        assertNull(car.item("playlist/${id + 1}"))
    }

    @Test fun pagesCoverTheWholeListOnce() = runBlocking {
        index.value = LibraryIndex((1L..25L).map { song(it, "Song ${100 + it}") })
        val pages = (0..3).map { car.children("songs", it, 10)!! }
        assertEquals(listOf(10, 10, 5, 0), pages.map { it.size })
        assertEquals(car.children("songs")!!.map { it.mediaId }, pages.flatten().map { it.mediaId })
    }

    @Test fun songsWaitForTheFirstScan() = runBlocking {
        val scanned = CompletableDeferred<LibraryIndex>()
        val waiting = carLibrary { scanned.await() }
        val songs = async(Dispatchers.Default) { waiting.children("songs") }
        delay(100)
        assertFalse(songs.isCompleted)
        scanned.complete(index.value)
        assertEquals(4, songs.await()!!.size)
    }

    @Test fun aScanThatNeverEndsGivesAMessageInsteadOfHanging() = runBlocking {
        val stuck = carLibrary(waitMs = 50) { awaitCancellation() }
        withTimeout(5_000) {
            for (tab in listOf("songs", "playlists", "favorites", "folders")) {
                assertMessage("Still reading your music", stuck.children(tab))
            }
            assertEquals(4, stuck.children("root")!!.size)
            assertNull(stuck.queueFor("songs/track/1"))
            assertNull(stuck.queueForSearch(""))
            assertNull(stuck.children("rác"))
        }
    }

    private suspend fun assertMessage(start: String, rows: List<MediaItem>?) {
        val message = rows!!.single()
        assertTrue(message.mediaMetadata.title.toString(), message.mediaMetadata.title!!.startsWith(start))
        assertFalse(message.playable())
        assertEquals("it can be opened and has nothing inside", emptyList<MediaItem>(), car.children(message.mediaId))
        assertNotNull(car.item(message.mediaId))
        assertNull(car.queueFor(message.mediaId))
    }

    @Test fun missingPermissionIsExplained() = runBlocking {
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertEquals("songs the app received itself still show", 4, rows("songs").size)
        index.value = LibraryIndex(emptyList())
        for (tab in listOf("songs", "playlists", "favorites", "folders")) {
            assertMessage("Allow music access", car.children(tab))
        }
    }

    @Test fun emptyListsAreEmptyAnswers() = runBlocking {
        index.value = LibraryIndex(emptyList())
        for (tab in listOf("songs", "playlists", "favorites", "folders")) {
            assertEquals(tab, if (tab == "playlists") listOf("Favorites") else emptyList(), rows(tab).titles())
        }
        assertNull(car.queueForSearch(""))
    }

    @Test fun unreadableDatabaseIsExplained() = runBlocking {
        val id = playlist("Mix", a)
        db.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE playlist_tracks")
            execSQL("DROP TABLE playlists")
            execSQL("DROP TABLE favorites")
        }
        for (list in listOf("playlists", "favorites", "playlist/$id")) {
            assertMessage("Couldn't read your playlists", car.children(list))
        }
        assertNull(car.queueFor("playlist/$id/track/1"))
        assertEquals(4, rows("songs").size)
    }

    @Test fun lyricsAreRowsWithAMarkOnTheFirst() = runBlocking {
        lyrics.value = LyricScreen.Lines(listOf("A", "B"), singing = true)
        val rows = rows("lyrics")
        assertEquals(listOf("▶\uFE0E A", "\u2003 B"), rows.titles())
        assertEquals(listOf("lyrics/line/0", "lyrics/line/1"), rows.map { it.mediaId })
        assertTrue(rows.all { it.playable() && !it.browsable() })
        assertEquals("\u2003 B", car.item("lyrics/line/1")?.mediaMetadata?.title)
        for (bad in listOf("lyrics/line/2", "lyrics/line/-1", "lyrics/line/x", "lyrics/", "lyrics/track/1")) assertNull(bad, car.item(bad))
        assertNull("a line is not a song", car.queueFor("lyrics/line/0"))
        lyrics.value = LyricScreen.Lines(listOf("B"), singing = false)
        assertEquals(listOf("\u2003 B"), rows("lyrics").titles())
    }

    @Test fun theLyricsTabSaysWhyItIsEmpty() = runBlocking {
        for ((screen, text) in listOf(
            LyricScreen.Off to "Turn on Lyrics in the player to see them here",
            LyricScreen.Idle to "Play a song to see its lyrics",
            LyricScreen.Loading to "Looking for lyrics…",
            LyricScreen.None to "No synced lyrics for this song",
            LyricScreen.Failed to "Couldn't load lyrics. Check your internet connection.",
        )) {
            lyrics.value = screen
            assertMessage(text, car.children("lyrics"))
            assertEquals(text, rows("lyrics").titles().single())
        }
    }

    @Test fun theLyricsTabDoesNotWaitForTheLibrary() = runBlocking {
        val stuck = carLibrary { awaitCancellation() }
        lyrics.value = LyricScreen.Lines(listOf("A"), singing = true)
        assertEquals(1, withTimeout(1_000) { stuck.children("lyrics") }!!.size)
        changes("lyrics", stuck) { next ->
            lyrics.value = LyricScreen.None
            assertEquals(1, next())
        }
    }

    @Test fun everyNewLineIsReported() = changes("lyrics") { next ->
        assertNull("nothing changed yet", next())
        lyrics.value = LyricScreen.Lines(listOf("A", "B"), singing = true)
        assertEquals(2, next())
        lyrics.value = LyricScreen.None
        assertEquals(1, next())
    }

    @Test fun aNewFavoriteChangesThePlaylistsTab() = changes("playlists") { next ->
        collection.toggleFavorite(a)
        assertEquals(1, next())
        assertEquals("1 song", rows("playlists").single().mediaMetadata.subtitle)
    }

    private fun changes(parentId: String, car: CarLibrary = this.car, block: suspend (next: suspend () -> Int?) -> Unit) =
        runBlocking {
            val changes = car.changesOf(parentId).produceIn(this)
            delay(300)
            block { withTimeoutOrNull(1_000) { changes.receiveCatching().getOrNull() } }
            changes.cancel()
        }

    @Test fun onlyTheListThatChangedIsReported() = runBlocking {
        val mix = playlist("Mix", a, b)
        val other = playlist("Other", c)
        changes("playlist/$mix") { next ->
            collection.add(other, a)
            index.value = LibraryIndex(listOf(sonTung, c, b, a))
            assertNull("another playlist, and a rescan that found the same songs", next())
            collection.move(mix, 0, 1)
            assertEquals(2, next())
            collection.remove(mix, 0)
            assertEquals(1, next())
        }
        changes("songs") { next ->
            collection.toggleFavorite(a)
            collection.add(mix, c)
            assertNull(next())
            index.value = LibraryIndex(listOf(a, b, c))
            assertEquals(3, next())
        }
        changes("folder/${Uri.encode("Music/")}") { next ->
            index.value = LibraryIndex(listOf(a, b))
            assertNull("only another folder changed", next())
            index.value = LibraryIndex(listOf(b))
            assertEquals(0, next())
        }
        assertEquals("nothing to watch", emptyList<Int>(), car.changesOf("rác").toList())
        assertEquals("the tabs never change", emptyList<Int>(), car.changesOf("root").toList())
    }

    @Test fun aMessageGoesAwayWithItsCause() {
        shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        index.value = LibraryIndex(emptyList())
        changes("songs") { next ->
            shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
            index.value = LibraryIndex(emptyList())
            assertEquals("allowed now, still no songs", 0, next())
        }
        fun rename(from: String, to: String) = db.openHelper.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to")
        rename("favorites", "hidden")
        changes("favorites") { next ->
            assertMessage("Couldn't read your playlists", car.children("favorites"))
            rename("hidden", "favorites")
            assertEquals("readable again, still empty", 0, next())
            assertEquals(emptyList<MediaItem>(), car.children("favorites"))
        }
    }

    /** Màn hình xe đang hiện "Still reading": đọc xong thì phải báo để nó tải lại. */
    @Test fun aLateFirstScanIsReported() {
        val scanned = Channel<LibraryIndex>(1)
        changes("songs", carLibrary(waitMs = 50) { scanned.receive() }) { next ->
            scanned.send(index.value)
            assertEquals(4, next())
        }
    }
}
