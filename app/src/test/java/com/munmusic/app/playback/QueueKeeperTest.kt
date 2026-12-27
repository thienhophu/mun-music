package com.munmusic.app.playback

import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.library.LibraryIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.concurrent.ExecutionException

/** Session, trình phát và MediaBrowser thật; chỉ âm thanh là giả. Mỗi [Service] là một lần service chạy. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueKeeperTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store by lazy { QueueStore(File(folder.root, "queue"), appScope) }
    private val library = MutableStateFlow(LibraryIndex(tracks(1L..30L)))
    private val running = mutableListOf<Service>()

    private inner class Service {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val player = QueuePlayer(testExoPlayer())
        val keeper = QueueKeeper(player, store, library, scope)
        val callback = SessionCallback(scope, testCarLibrary(library), keeper, testCollection(library))
        val session = MediaLibrarySession.Builder(context, player, callback).setId("${running.size}").build()
        private val browsers = mutableListOf<MediaBrowser>()

        init {
            running += this
        }

        fun connect(): MediaBrowser = MediaBrowser.Builder(context, session.token).buildAsync().result().also { browsers += it }

        fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.toLong() }

        fun stop() {
            if (!running.remove(this)) return
            keeper.save()
            scope.cancel()
            browsers.forEach { it.release() }
            session.release()
            player.release()
        }
    }

    @After fun release() {
        running.toList().forEach { it.stop() }
        appScope.cancel()
    }

    private fun <T> ListenableFuture<T>.result(): T {
        waitUntil("an answer") { isDone }
        return get()
    }

    private fun items(ids: LongRange) = tracks(ids).map { it.toMediaItem() }
    private fun load() = runBlocking { store.load() }
    private fun savedIds() = load()?.songs?.map { it.id }

    /** Để việc ở luồng nền, nếu có, kịp tới nơi. */
    private fun settle() {
        val end = System.currentTimeMillis() + 300
        waitUntil("time passed") { System.currentTimeMillis() > end }
    }

    private fun saveQueue(ids: LongRange = 1L..5L, index: Int = 2, positionMs: Long = 61_000, order: List<Int>? = null, repeat: Int = 0) =
        store.save(QueueSnapshot(items(ids), index, positionMs, order, repeat))

    @Test fun everyChangeWorthKeepingIsSaved() = with(Service()) {
        val app = connect()
        app.setMediaItems(items(1L..5L), 1, 10_000)
        waitUntil("queue") { savedIds() == (1L..5L).toList() && load()?.index == 1 }
        app.prepare()
        app.play()
        waitUntil("playing") { player.isPlaying }
        app.seekTo(3, 50_000)
        waitUntil("song change") { load()!!.let { it.index == 3 && it.positionMs >= 50_000 } }
        waitUntil("played on") { player.currentPosition > 51_000 }
        app.pause()
        waitUntil("pause") { !player.playWhenReady && load()!!.positionMs > 51_000 }
        app.removeMediaItem(0)
        waitUntil("removed") { savedIds() == (2L..5L).toList() && load()?.index == 2 }
        app.repeatMode = Player.REPEAT_MODE_ONE
        app.shuffleModeEnabled = true
        waitUntil("modes") { load()!!.let { it.repeatMode == Player.REPEAT_MODE_ONE && it.order?.first() == 2 } }
        app.shuffleModeEnabled = false
        waitUntil("shuffle off") { load()!!.order == null }
        player.seekTo(70_000)
        stop()
        assertEquals("service stop", 70_000L, load()!!.positionMs)
    }

    @Test fun playingAloneWritesNothing() = with(Service()) {
        player.setMediaItems(items(1L..2L), 0, 0)
        player.prepare()
        player.play()
        waitUntil("playing") { player.isPlaying && player.currentPosition > 100 }
        settle()
        val before = load()!!.positionMs
        val from = player.currentPosition
        waitUntil("played on") { player.currentPosition > from + 3_000 }
        assertEquals(before, load()!!.positionMs)
    }

    @Test fun theLastSongPlayedToItsEndStartsAgain() = with(Service()) {
        player.setMediaItems(items(1L..2L), 1, 179_000)
        player.prepare()
        player.play()
        waitUntil("ended") { player.playbackState == Player.STATE_ENDED && load()!!.positionMs == 0L }
        assertEquals(1, load()!!.index)
    }

    @Test fun clearingTheQueueClearsTheSave() = with(Service()) {
        val app = connect()
        app.setMediaItems(items(1L..1L))
        waitUntil("saved") { savedIds() == listOf(1L) }
        app.removeMediaItem(0)
        waitUntil("cleared") { player.mediaItemCount == 0 && load() == null }
        stop()
        assertNull(load())
        with(Service()) {
            connect()
            settle()
            assertEquals(0, player.mediaItemCount)
        }
    }

    @Test fun aServiceThatNeverHadAQueueKeepsTheSave() = with(Service()) {
        saveQueue()
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        settle()
        stop()
        assertEquals((1L..5L).toList(), savedIds())
    }

    @Test fun theAppGetsItsQueueBackPausedAndUnopened() = with(Service()) {
        saveQueue(order = listOf(4, 2, 0, 1, 3), repeat = Player.REPEAT_MODE_ALL)
        player.play()
        connect()
        waitUntil("restored") { ids() == (1L..5L).toList() }
        settle()
        assertEquals(2 to 61_000L, player.currentMediaItemIndex to player.currentPosition)
        assertEquals(listOf(4, 2, 0, 1, 3), player.currentTimeline.playOrder(player.shuffleModeEnabled))
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertFalse(player.playWhenReady)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals("saved again as it was", listOf(4, 2, 0, 1, 3), load()!!.order)
    }

    @Test fun restoringWaitsForTheLibrary() = with(Service()) {
        val songs = library.value
        library.value = LibraryIndex(emptyList())
        saveQueue()
        connect()
        settle()
        assertEquals(0, player.mediaItemCount)
        library.value = songs
        waitUntil("restored") { ids() == (1L..5L).toList() }
    }

    @Test fun onlySongsFromTheLibraryComeBack() = with(Service()) {
        saveQueue(29L..33L, index = 1)
        connect()
        waitUntil("restored") { ids() == listOf(29L, 30L) }
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test fun aPlayingQueueIsNotReplaced() = with(Service()) {
        player.setMediaItems(items(7L..8L), 1, 0)
        player.prepare()
        player.play()
        waitUntil("playing") { player.isPlaying }
        saveQueue()
        connect()
        settle()
        assertEquals(listOf(7L, 8L), ids())
        assertTrue(player.isPlaying)
    }

    @Test fun aChoiceMadeDuringTheRestoreWins() = with(Service()) {
        val songs = library.value
        library.value = LibraryIndex(emptyList())
        saveQueue(order = listOf(4, 2, 0, 1, 3), repeat = Player.REPEAT_MODE_ALL)
        connect()
        settle()
        player.setMediaItems(items(7L..8L), 1, 0)
        library.value = songs
        settle()
        assertEquals(listOf(7L, 8L), ids())
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
    }

    /** Cùng lúc với bản lưu được nạp; bên nào tới trước thì bài người dùng chọn vẫn thắng. */
    @Test fun aChoiceSentWithTheConnectionWins() = with(Service()) {
        saveQueue()
        val app = connect()
        app.setMediaItems(items(7L..8L), 1, 0)
        app.prepare()
        app.play()
        waitUntil("the choice plays") { ids() == listOf(7L, 8L) && player.isPlaying }
        settle()
        assertEquals(listOf(7L, 8L), ids())
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test fun aQueueFilledAndClearedDuringTheRestoreStaysEmpty() = with(Service()) {
        val songs = library.value
        library.value = LibraryIndex(emptyList())
        saveQueue()
        connect()
        settle()
        player.setMediaItems(items(7L..7L))
        player.clearMediaItems()
        library.value = songs
        settle()
        assertEquals(0, player.mediaItemCount)
        assertNull(load())
    }

    /** Như trên, ở mọi bước của việc nạp, tới cả lúc bản cũ đã đọc xong và chỉ còn chờ luồng chính. */
    @Test fun aQueueFilledAndClearedJustBeforeTheRestoreStaysEmpty() {
        val main = shadowOf(Looper.getMainLooper())
        for (steps in 0..30) {
            val service = Service()
            with(service) {
                saveQueue()
                settle()
                keeper.restoreIfEmpty()
                repeat(steps) {
                    // Việc ở luồng khác xong thì luồng chính mới có việc tiếp.
                    val end = System.currentTimeMillis() + 300
                    while (main.isIdle && System.currentTimeMillis() < end) Thread.sleep(2)
                    if (!main.isIdle) main.runOneTask()
                }
                if (player.mediaItemCount > 0) {
                    assertTrue("the restore takes several steps, was $steps", steps > 1)
                    return
                }
                player.setMediaItems(items(7L..7L))
                player.clearMediaItems()
                settle()
                assertEquals("cleared after $steps steps", 0, player.mediaItemCount)
                assertNull(load())
            }
            service.stop()
        }
        throw AssertionError("the queue was never restored")
    }

    /** Xe đã đi rồi thì lần nạp sau, do app hỏi, không được mở file hay hiện thông báo. */
    @Test fun onlyTheRestoreTheCarAskedForOpensTheSong() = with(Service()) {
        keeper.showInCar()
        settle()
        assertEquals("nothing was saved", 0, player.mediaItemCount)
        saveQueue()
        keeper.restoreIfEmpty()
        waitUntil("restored for the app") { ids() == (1L..5L).toList() }
        assertEquals(Player.STATE_IDLE, player.playbackState)

        player.clearMediaItems()
        settle()
        saveQueue()
        keeper.showInCar()
        waitUntil("restored for the car") { ids() == (1L..5L).toList() }
        assertNotEquals(Player.STATE_IDLE, player.playbackState)
        assertFalse(player.playWhenReady)

        player.stop()
        player.clearMediaItems()
        settle()
        saveQueue()
        keeper.restoreIfEmpty()
        waitUntil("restored for the app again") { ids() == (1L..5L).toList() }
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test fun modesChosenDuringTheRestoreStay() = with(Service()) {
        val songs = library.value
        library.value = LibraryIndex(emptyList())
        saveQueue(order = listOf(4, 2, 0, 1, 3), repeat = Player.REPEAT_MODE_ALL)
        connect()
        player.repeatMode = Player.REPEAT_MODE_ONE
        settle()
        library.value = songs
        waitUntil("restored") { ids() == (1L..5L).toList() }
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
        assertFalse(player.shuffleModeEnabled)
    }

    private val car = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.example.car", /* pid = */ 1, Process.myUid() + 1, 0, 0, /* trusted = */ true, Bundle.EMPTY, true,
    )

    @Test fun playOnAnEmptyQueueContinuesTheSavedOne() = with(Service()) {
        val app = connect()
        saveQueue(order = listOf(4, 2, 0, 1, 3), repeat = Player.REPEAT_MODE_ALL)
        app.play()
        waitUntil("playing") { player.isPlaying }
        assertEquals((1L..5L).toList(), ids())
        assertEquals(2, player.currentMediaItemIndex)
        assertTrue(player.currentPosition >= 61_000)
        assertEquals(listOf(4, 2, 0, 1, 3), player.currentTimeline.playOrder(player.shuffleModeEnabled))
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
    }

    @Test fun askingWhatWouldPlayChangesNothing() = with(Service()) {
        saveQueue(order = listOf(4, 2, 0, 1, 3))
        val hint = callback.onPlaybackResumption(session, car, isForPlayback = false).result()
        assertEquals(listOf("3"), hint.mediaItems.map { it.mediaId })
        assertEquals(61_000L, hint.startPositionMs)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun aSaveWithNothingLeftFallsBackToAllSongs() = with(Service()) {
        saveQueue(91L..95L)
        val all = callback.onPlaybackResumption(session, car, isForPlayback = true).result()
        assertEquals(library.value.tracks.map { "${it.id}" }, all.mediaItems.map { it.mediaId })
        assertEquals(0 to C.TIME_UNSET, all.startIndex to all.startPositionMs)
    }

    /** Quét lần đầu lâu hơn thời gian chờ, rồi vừa kịp xong: phát mọi bài lúc này là ghi đè lên hàng chờ đã lưu. */
    @Test fun aSlowFirstScanDoesNotReplaceTheSavedQueue() = with(Service()) {
        saveQueue()
        for (isForPlayback in listOf(true, false)) {
            var asked = 0
            val slow = CarLibrary(
                { if (asked++ == 0) awaitCancellation() else library.value },
                testCollection(library), context, library, waitMs = 50,
            )
            val answer = SessionCallback(appScope, slow, keeper, testCollection(library)).onPlaybackResumption(session, car, isForPlayback)
            waitUntil("an answer") { answer.isDone }
            assertThrows(ExecutionException::class.java) { answer.get() }
        }
        assertEquals((1L..5L).toList(), savedIds())
        assertEquals(0, player.mediaItemCount)
    }

    /** Media3 phát hàng chờ đang có khi câu trả lời là lỗi, nên bài vừa chọn không bị đè. */
    @Test fun aChoiceMadeWhileResumingIsNotReplaced() = with(Service()) {
        saveQueue()
        val answer = callback.onPlaybackResumption(session, car, isForPlayback = true)
        player.setMediaItems(items(7L..8L), 1, 0)
        waitUntil("an answer") { answer.isDone }
        assertThrows(ExecutionException::class.java) { answer.get() }
        assertEquals(listOf(7L, 8L), ids())
    }

    /** Chuyển bài hay tạm dừng không được đọc lại hàng nghìn bài trên luồng chính. */
    @Test fun aLongQueueIsReadOnlyWhenItChanges() = with(Service()) {
        library.value = LibraryIndex(tracks(1L..5000L))
        saveQueue(1L..5000L, index = 4321, order = (0 until 5000).reversed().toList())
        connect()
        waitUntil("restored") { player.mediaItemCount == 5000 }
        assertEquals(4321, player.currentMediaItemIndex)
        settle()
        val snapshots = mutableListOf<List<MediaItem>>()
        fun remember() = QueueKeeper::class.java.getDeclaredField("items").apply { isAccessible = true }
            .get(keeper).let { @Suppress("UNCHECKED_CAST") snapshots.add(it as List<MediaItem>) }
        remember()
        player.seekToNextMediaItem()
        waitUntil("saved") { load()?.index == 4320 }
        remember()
        assertSame(snapshots[0], snapshots[1])
        player.removeMediaItem(0)
        waitUntil("saved") { load()?.songs?.size == 4999 }
        remember()
        assertNotSame(snapshots[1], snapshots[2])
    }
}
