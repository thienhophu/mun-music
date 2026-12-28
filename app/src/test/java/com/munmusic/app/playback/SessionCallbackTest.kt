package com.munmusic.app.playback

import android.Manifest
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.room.Room
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.ExecutionException

/** Session thật và MediaBrowser thật của Media3 nói chuyện với nhau; chỉ âm thanh là giả. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SessionCallbackTest {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val library = MutableStateFlow(LibraryIndex(tracks(1L..30L)))
    private val db = Room.inMemoryDatabaseBuilder(context, CollectionDb::class.java).build()
    private val collection = CollectionRepository(db, library)
    private val player = QueuePlayer(testExoPlayer())
    private val errors = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    private val callback = SessionCallback(scope, testCarLibrary(library, db), testQueueKeeper(player, library, scope), collection) { session, controller, error ->
        errors += controller.packageName to error.message
        session.sendError(controller, error)
    }
    private val session = MediaLibrarySession.Builder(context, player, callback).build()
    private val changed = mutableListOf<Pair<String, Int>>()
    private val searched = mutableListOf<Pair<String, Int>>()
    private val browser by lazy {
        val listener = object : MediaBrowser.Listener {
            override fun onChildrenChanged(browser: MediaBrowser, parentId: String, count: Int, params: LibraryParams?) {
                changed += parentId to count
            }

            override fun onSearchResultChanged(browser: MediaBrowser, query: String, count: Int, params: LibraryParams?) {
                searched += query to count
            }
        }
        MediaBrowser.Builder(context, session.token).setListener(listener).buildAsync().result()
    }

    @After fun release() {
        browser.release()
        scope.cancel()
        session.release()
        player.release()
        db.close()
    }

    private fun <T> ListenableFuture<T>.result(): T {
        waitUntil("an answer") { isDone }
        return get()
    }

    private fun children(id: String, page: Int = 0, size: Int = 100): LibraryResult<ImmutableList<MediaItem>> =
        browser.getChildren(id, page, size, null).result()

    private fun queue() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }

    private fun pick(item: MediaItem) {
        browser.setMediaItem(item)
        browser.prepare()
        browser.play()
    }

    private fun controller(uid: Int, trusted: Boolean, name: String = "com.example.other", verified: Boolean = true, version: Int = 0) =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            name, /* pid = */ 1, uid, version, /* interfaceVersion = */ 0, trusted, Bundle.EMPTY, verified,
        )

    private fun connect(controller: MediaSession.ControllerInfo) = callback.onConnect(session, controller)
    private val stranger = Process.myUid() + 1
    private val auto = "com.google.android.projection.gearhead"

    @Test fun untrustedAppIsRejected() = assertFalse(connect(controller(stranger, trusted = false)).isAccepted)

    @Test fun thisAppMayDoEverything() {
        val result = connect(controller(Process.myUid(), trusted = false))
        assertTrue(result.isAccepted)
        assertEquals(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS, result.availablePlayerCommands)
    }

    /** Android Auto có thể không được hệ thống tin cậy; lúc đó Media3 mặc định chỉ cho xem. */
    @Test fun systemAndAndroidAutoMayBrowseAndPlay() {
        for (other in listOf(controller(stranger, trusted = true), controller(stranger, trusted = false, name = auto))) {
            val result = connect(other)
            assertTrue(result.isAccepted)
            for (command in listOf(
                Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE,
            )) assertTrue("$command", result.availablePlayerCommands.contains(command))
            assertFalse(result.availablePlayerCommands.contains(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS))
            for (command in listOf(
                SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT, SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN,
                SessionCommand.COMMAND_CODE_LIBRARY_SEARCH,
            )) assertTrue("$command", result.availableSessionCommands.contains(command))
        }
    }

    @Test fun anAppOnlyClaimingToBeAndroidAutoIsRejected() {
        assertFalse(connect(controller(stranger, trusted = false, name = auto, verified = false)).isAccepted)
        assertFalse(connect(controller(stranger, trusted = false, name = auto, verified = false, version = 5)).isAccepted)
    }

    @Test @Config(sdk = [31]) fun olderAndroidCannotVerifyTheNameOnTheLegacyPath() {
        assertTrue(connect(controller(stranger, trusted = false, name = auto, verified = false)).isAccepted)
        assertFalse(connect(controller(stranger, trusted = false, name = auto, verified = false, version = 5)).isAccepted)
    }

    @Test fun browsingFromRootToASongPlaysItsList() {
        val root = browser.getLibraryRoot(null).result().value!!
        val tabs = children(root.mediaId).value!!
        assertEquals(listOf("songs", "playlists", "folders", "lyrics"), tabs.map { it.mediaId })
        val folder = children(tabs[2].mediaId).value!!.single()
        val songs = children(folder.mediaId).value!!
        assertEquals(30, songs.size)
        pick(songs[6])
        waitUntil("playing") { player.playWhenReady && player.mediaItemCount == 30 }
        assertEquals(library.value.tracks.map { it.id }, queue())
        assertEquals(songs[6].mediaId.substringAfterLast('/'), player.currentMediaItem?.mediaId)
        assertEquals(songs[6], browser.getItem(songs[6].mediaId).result().value)
    }

    @Test fun pagesAreAnswered() {
        assertEquals(listOf(12, 12, 6, 0), (0..3).map { children("songs", it, 12).value!!.size })
    }

    @Test fun anUnpagedLegacyRequestIsKeptSmall() {
        library.value = LibraryIndex(tracks(1L..3000L))
        val legacy = controller(stranger, trusted = true)
        val songs = callback.onGetChildren(session, legacy, "songs", 0, Int.MAX_VALUE, null).result()
        val rows = songs.value!!
        assertTrue("${rows.size} rows", rows.size in 200..500)
        assertEquals("Showing the first ${rows.size - 1} of 3000", rows.last().mediaMetadata.title)
        assertFalse(rows.last().mediaMetadata.isPlayable!!)
        assertEquals(children("songs", 0, rows.size - 1).value, rows.dropLast(1))
        val found = callback.onGetSearchResult(session, legacy, "", 0, Int.MAX_VALUE, null).result().value!!
        assertTrue(found.last().mediaMetadata.title!!.startsWith("Showing the first"))
        assertEquals("a page that was asked for is not touched", 50,
            callback.onGetChildren(session, legacy, "songs", 59, 50, null).result().value!!.size)
        assertEquals(3000, children("songs", 0, 5000).value!!.size)
    }

    /** Đo đúng gói mà Media3 gửi cho Android Auto; Media3 âm thầm cắt phần vượt 256 KB, kể cả dòng báo đã cắt. */
    @Test fun aCutListFitsInWhatMedia3Sends() {
        val folder = "Music/" + "Những bản tình ca bất hủ của chúng ta/".repeat(3)
        library.value = LibraryIndex(tracks(1L..3000L).map { it.copy(title = "Đừng làm trái tim anh đau ${it.id}", relativePath = folder) })
        val legacy = controller(stranger, trusted = true)
        for (id in listOf("songs", "folder/" + Uri.encode(folder))) {
            val rows = callback.onGetChildren(session, legacy, id, 0, Int.MAX_VALUE, null).result().value!!
            val parcel = Parcel.obtain()
            rows.forEach { parcel.writeParcelable(toLegacyRow(it), 0) }
            assertTrue("$id: ${rows.size} rows, ${parcel.dataSize()} bytes", parcel.dataSize() in 100_000 until 256 * 1024)
            parcel.recycle()
        }
    }

    private fun toLegacyRow(item: MediaItem): Parcelable =
        Class.forName("androidx.media3.session.LegacyConversions")
            .getDeclaredMethod("convertToBrowserItem", MediaItem::class.java, Bitmap::class.java)
            .apply { isAccessible = true }.invoke(null, item, null) as Parcelable

    private fun ask(item: MediaItem, by: MediaSession.ControllerInfo = controller(stranger, trusted = true)) {
        val answer = callback.onSetMediaItems(session, by, listOf(item), C.INDEX_UNSET, C.TIME_UNSET)
        waitUntil("an answer") { answer.isDone }
        assertThrows(ExecutionException::class.java) { answer.get() }
    }

    @Test fun aRefusedRequestIsExplainedInTheCarAndMusicGoesOn() {
        pick(track(3).toMediaItem())
        waitUntil("playing") { player.isPlaying }
        ask(search("secret song name"))
        ask(MediaItem.Builder().setMediaId("songs/track/99").build())
        assertEquals(List(2) { "com.example.other" to "No songs found" }, errors.toList())
        settle()
        assertTrue(player.isPlaying)
        assertNull(player.playerError)
        assertEquals(listOf(3L), queue())
        val logged = ShadowLog.getLogs().filter { "PlaybackService" == it.tag }
        assertTrue(logged.isNotEmpty())
        assertTrue(logged.none { "secret" in it.msg || "secret" in it.throwable?.toString().orEmpty() })
    }

    @Test fun touchingALyricLineChangesNothing() {
        pick(track(3).toMediaItem())
        waitUntil("playing") { player.isPlaying }
        ask(MediaItem.Builder().setMediaId("lyrics/line/2").build())
        settle()
        assertEquals("not a failed request, so nothing to explain", emptyList<Any>(), errors.toList())
        assertEquals(listOf(3L), queue())
        assertTrue(player.isPlaying)
    }

    @Test fun withoutPermissionTheCarSaysSo() {
        library.value = LibraryIndex(emptyList())
        ask(search(""))
        val resumed = callback.onPlaybackResumption(session, controller(stranger, true), isForPlayback = true)
        waitUntil("an answer") { resumed.isDone }
        assertEquals(List(2) { "Allow music access in Mun Music on your phone" }, errors.map { it.second })
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        ask(search(""))
        assertEquals("No songs found", errors.last().second)
    }

    @Test fun unreadablePlaylistsAreExplained() {
        db.openHelper.writableDatabase.execSQL("DROP TABLE favorites")
        ask(MediaItem.Builder().setMediaId("favorites/track/1").build())
        assertEquals("Couldn't read your playlists and favorites", errors.single().second)
    }

    /** App tự báo lỗi của mình; và hỏi trước xem sẽ phát gì thì không phải người dùng bấm. */
    @Test fun onlyRequestsFromOutsideAreExplained() {
        ask(search("nothing like this"), controller(Process.myUid(), trusted = true))
        library.value = LibraryIndex(emptyList())
        val hint = callback.onPlaybackResumption(session, controller(stranger, true), isForPlayback = false)
        waitUntil("an answer") { hint.isDone }
        assertEquals(emptyList<Any>(), errors.toList())
    }

    @Test fun badRequestsAreErrorsAndKeepTheQueue() {
        pick(track(3).toMediaItem())
        waitUntil("playing") { queue() == listOf(3L) }
        for (id in listOf("rác", "playlist/999", "songs/track/1", "/")) {
            assertEquals(id, SessionError.ERROR_BAD_VALUE, children(id).resultCode)
        }
        assertEquals(SessionError.ERROR_BAD_VALUE, browser.getItem("rác").result().resultCode)
        assertTrue(browser.subscribe("rác", null).result().resultCode < 0)
        val uri = Uri.parse("content://media/external/audio/media/5")
        val bad = listOf(
            MediaItem.Builder().setMediaId("rác").build(),
            MediaItem.EMPTY,
            MediaItem.Builder().setMediaId("songs/track/99").setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build(),
            search("no such song"),
        )
        for (item in bad) {
            pick(item)
            browser.addMediaItem(item)
        }
        browser.addMediaItem(MediaItem.Builder().setMediaId("songs/track/4").build())
        waitUntil("only the good one was added") { queue().size > 1 }
        assertEquals(listOf(3L, 4L), queue())
    }

    private fun search(query: String) = MediaItem.Builder()
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build()).build()

    @Test fun spokenRequestsPlay() {
        pick(search("song 12"))
        waitUntil("one match") { queue() == listOf(12L) }
        pick(search(""))
        waitUntil("everything") { queue().size == 30 }
        assertTrue(player.playWhenReady)
    }

    @Test fun searchingReportsAndListsMatches() {
        assertEquals(LibraryResult.RESULT_SUCCESS, browser.search("song 2", null).result().resultCode)
        waitUntil("reported") { searched.isNotEmpty() }
        val expected = library.value.search("song 2").map { it.title }
        assertEquals(listOf("song 2" to expected.size), searched)
        val results = browser.getSearchResult("song 2", 0, 100, null).result().value!!
        assertEquals(expected, results.map { it.mediaMetadata.title.toString() })
    }

    @Test fun playOnAnEmptyQueuePlaysEverything() {
        val hint = callback.onPlaybackResumption(session, controller(stranger, true), isForPlayback = false).result()
        assertEquals(1, hint.mediaItems.size)
        assertEquals(C.TIME_UNSET, hint.startPositionMs)
        browser.play()
        waitUntil("all songs") { queue().size == 30 && player.playWhenReady }
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test fun playOnAnEmptyLibraryDoesNothing() {
        library.value = LibraryIndex(emptyList())
        browser.play()
        browser.setShuffleModeEnabled(true)
        waitUntil("later command ran") { player.shuffleModeEnabled }
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun onlyOpenListsThatChangedAreReported() {
        val mix = runBlocking { collection.createPlaylist("Mix").also { collection.add(it, track(1)) } }
        val list = "playlist/$mix"
        for (id in listOf(list, "songs")) {
            assertEquals(LibraryResult.RESULT_SUCCESS, browser.subscribe(id, null).result().resultCode)
        }
        // Media3 luôn báo một lần ngay khi đăng ký.
        waitUntil("subscribed") { changed.map { it.first }.toSet() == setOf(list, "songs") }
        settle()
        changed.clear()

        library.value = LibraryIndex(tracks(1L..30L))
        runBlocking { collection.toggleFavorite(track(2)) }
        settle()
        assertEquals("nothing on screen changed", emptyList<Any>(), changed)

        runBlocking { collection.add(mix, track(2)) }
        waitUntil("playlist reported") { changed == listOf(list to 2) }
        library.value = LibraryIndex(tracks(1L..31L))
        waitUntil("songs reported") { changed == listOf(list to 2, "songs" to 31) }

        browser.unsubscribe(list).result()
        runBlocking { collection.add(mix, track(3)) }
        settle()
        assertEquals("closed lists stay quiet", 2, changed.size)
        browser.subscribe(list, null).result()
        waitUntil("open again") { changed.size == 3 }
        settle()
        runBlocking { collection.add(mix, track(4)) }
        waitUntil("reported again") { changed.last() == list to 4 }
    }

    /** Để việc ở luồng nền, nếu có, kịp tới nơi. */
    private fun settle() {
        val end = System.currentTimeMillis() + 400
        waitUntil("time passed") { System.currentTimeMillis() > end }
    }

    @Test fun theLyricsButtonComesFirstAndOnlyInTheCar() {
        player.setMediaItem(track(1).toMediaItem())
        fun names(lyrics: Boolean?) = controlButtons(context, player, emptySet(), lyrics).map { it.displayName.toString() }
        assertEquals(listOf("Shuffle off", "Not in favorites", "Repeat off"), names(null))
        assertEquals(listOf("Lyrics off", "Not in favorites", "Shuffle off", "Repeat off"), names(false))
        assertEquals("Lyrics on", names(true).first())
    }

    @Test fun shuffleAndRepeatButtonsFollowThePlayer() {
        fun buttons() = controlButtons(context, player, emptySet())
        fun icons() = buttons().map { it.icon }
        assertEquals(listOf(CommandButton.ICON_SHUFFLE_OFF, CommandButton.ICON_REPEAT_OFF), icons())
        val (shuffle, repeat) = buttons().map { it.sessionCommand!! }
        fun press(command: SessionCommand) =
            assertEquals(SessionResult.RESULT_SUCCESS, browser.sendCustomCommand(command, Bundle.EMPTY).result().resultCode)
        press(shuffle)
        press(repeat)
        assertEquals(listOf(CommandButton.ICON_SHUFFLE_ON, CommandButton.ICON_REPEAT_ALL), icons())
        press(shuffle)
        press(repeat)
        assertEquals(listOf(CommandButton.ICON_SHUFFLE_OFF, CommandButton.ICON_REPEAT_ONE), icons())
        assertEquals(
            listOf("Shuffle off", "Repeat this song"), buttons().map { it.displayName.toString() },
        )
        press(repeat)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        val unknown = callback.onCustomCommand(session, controller(stranger, true), SessionCommand("x", Bundle.EMPTY), Bundle.EMPTY)
        assertNull(SessionError.getErrorCodeName(unknown.result().resultCode).takeIf { it.isEmpty() })
        assertTrue(unknown.result().resultCode < 0)
        assertFalse(player.shuffleModeEnabled)
    }

    @Test fun aFavoriteThatCannotBeSavedIsExplained() {
        val car = controller(stranger, trusted = false, name = auto)
        val heart = SessionCommand("com.munmusic.app.FAVORITE", Bundle.EMPTY)
        val nothing = callback.onCustomCommand(session, car, heart, Bundle.EMPTY).result()
        assertEquals("nothing is playing", SessionError.ERROR_INVALID_STATE, nothing.resultCode)
        player.setMediaItem(track(1).toMediaItem())
        assertEquals(SessionResult.RESULT_SUCCESS, callback.onCustomCommand(session, car, heart, Bundle.EMPTY).result().resultCode)
        db.openHelper.writableDatabase.execSQL("DROP TABLE favorites")
        assertEquals(SessionError.ERROR_IO, callback.onCustomCommand(session, car, heart, Bundle.EMPTY).result().resultCode)
        assertEquals(listOf(auto to "Couldn't save the change"), errors.toList())
    }
}
