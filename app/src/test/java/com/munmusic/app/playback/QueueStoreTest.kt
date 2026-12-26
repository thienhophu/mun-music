package com.munmusic.app.playback

import androidx.media3.common.Player
import com.munmusic.app.library.LibraryIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.DataOutputStream
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class QueueStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "queue") }
    private val scope = CoroutineScope(Dispatchers.IO)

    @After fun stop() = scope.cancel()

    private fun items(ids: LongRange) = tracks(ids).map { it.toMediaItem() }
    private fun saved(ids: LongRange) = tracks(ids).map { SavedSong(it.id, it.key) }

    /** Đọc như khi app được mở lại: chỉ còn file. */
    private fun loadFromFile() = runBlocking { QueueStore(file, scope).load() }

    private fun saveToFile(snapshot: QueueSnapshot) {
        val store = QueueStore(file, scope)
        store.save(snapshot)
        waitUntil("written") { store.isWritten }
        assertEquals(snapshot.toSaved(), loadFromFile())
    }

    @Test fun everythingIsReadBackAfterTheProcessEnded() {
        assertNull(loadFromFile())
        saveToFile(QueueSnapshot(items(1L..4L), 2, 61_000, listOf(2, 0, 3, 1), Player.REPEAT_MODE_ALL))
        assertEquals(SavedQueue(saved(1L..4L), 2, 61_000, listOf(2, 0, 3, 1), Player.REPEAT_MODE_ALL), loadFromFile())
        saveToFile(QueueSnapshot(items(5L..5L), 0, 0))
        assertEquals(SavedQueue(saved(5L..5L), 0, 0, null, Player.REPEAT_MODE_OFF), loadFromFile())
    }

    @Test fun aClearedQueueLeavesNoFile() {
        saveToFile(QueueSnapshot(items(1L..4L), 2, 61_000))
        saveToFile(QueueSnapshot(emptyList()))
        assertFalse(file.exists())
    }

    /** Service mới có thể đọc trước khi bản lưu của service cũ được ghi. */
    @Test fun theNewestSaveIsReadBeforeItIsWritten() = runBlocking {
        saveToFile(QueueSnapshot(items(1L..4L), 2, 61_000))
        val stopped = CoroutineScope(Dispatchers.IO).also { it.cancel() }
        val store = QueueStore(file, stopped)
        store.save(QueueSnapshot(items(7L..8L), 1, 5))
        assertEquals(saved(7L..8L), store.load()?.songs)
        store.save(QueueSnapshot(emptyList()))
        assertNull(store.load())
    }

    @Test fun aDamagedFileIsIgnored() {
        saveToFile(QueueSnapshot(items(1L..40L), 2, 61_000, (0..39).shuffled(Random(1)), Player.REPEAT_MODE_ONE))
        val good = file.readBytes()
        for (size in good.indices) {
            file.writeBytes(good.copyOf(size))
            assertNull("cut at $size", loadFromFile())
        }
        file.writeBytes(good + 0)
        assertNull("too long", loadFromFile())
        val library = LibraryIndex(tracks(1L..40L))
        val random = Random(2)
        repeat(2_000) {
            // Sai một byte: hoặc bị bỏ, hoặc vẫn ra một hàng chờ mà trình phát nhận được.
            file.writeBytes(good.copyOf().also { it[random.nextInt(good.size)] = random.nextInt().toByte() })
            val queue = loadFromFile()?.restoreFrom(library) ?: return@repeat
            assertTrue(queue.index in queue.items.indices && queue.positionMs >= 0)
            assertEquals(queue.items.indices.toSet(), (queue.order ?: queue.items.indices.toList()).toSet())
        }
        repeat(200) {
            file.writeBytes(random.nextBytes(random.nextInt(300)))
            assertNull(loadFromFile())
        }
    }

    @Test fun anotherFormatIsIgnored() {
        saveToFile(QueueSnapshot(items(1L..2L), 0, 0))
        file.writeBytes(file.readBytes().also { it[3] = 99 })
        assertNull(loadFromFile())
    }

    /** Số lượng sai không được làm app xin hàng GB bộ nhớ. */
    @Test fun anAbsurdCountIsIgnored() {
        DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeInt(0)
            it.writeLong(0)
            it.writeInt(0)
            it.writeBoolean(true)
            it.writeInt(Int.MAX_VALUE)
        }
        assertNull(loadFromFile())
    }

    @Test fun thousandsOfSongsStaySmallAndQuick() {
        val order = (0 until 5000).shuffled(Random(3))
        val snapshot = QueueSnapshot(items(1L..5000L), 4321, 61_000, order)
        saveToFile(snapshot)
        assertTrue("${file.length()} bytes", file.length() < 200_000)
        val library = LibraryIndex(tracks(1L..5000L))
        val start = System.nanoTime()
        val queue = loadFromFile()!!.restoreFrom(library)!!
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms < 2_000)
        assertEquals(4322L, queue.items[queue.index].mediaId.toLong())
        assertEquals(order, queue.order)
    }

    private fun restore(queue: SavedQueue, vararg inLibrary: Long) =
        queue.restoreFrom(LibraryIndex(inLibrary.map { track(it) }))

    private fun RestoredQueue.ids() = items.map { it.mediaId.toLong() }

    @Test fun songsThatLeftAreDroppedAndTheRightOneStays() {
        val queue = SavedQueue(saved(1L..5L), 3, 61_000, null, Player.REPEAT_MODE_OFF)
        with(restore(queue, 2, 4, 5)!!) {
            assertEquals(listOf(2L, 4L, 5L), ids())
            assertEquals(1, index)
            assertEquals(61_000, positionMs)
        }
        with(restore(queue, 1, 5)!!) {
            assertEquals("the next one, from its start", 1 to 0L, index to positionMs)
        }
        with(restore(queue, 1, 2)!!) {
            assertEquals("nothing after it", 1 to 0L, index to positionMs)
        }
        assertNull(restore(queue, 9))
    }

    @Test fun theShuffleOrderSurvivesDroppedSongs() {
        // Phát: 4, 1, 5, 3, 2.
        val queue = SavedQueue(saved(1L..5L), 0, 61_000, listOf(3, 0, 4, 2, 1), Player.REPEAT_MODE_ALL)
        with(restore(queue, 2, 3, 4)!!) {
            assertEquals(listOf(4L, 3L, 2L), order!!.map { ids()[it] })
            assertEquals("the next one in the shuffled order", 3L, ids()[index])
            assertEquals(Player.REPEAT_MODE_ALL, repeatMode)
        }
    }

    @Test fun copiesOfASongAreToldApart() {
        val songs = listOf(1L, 2L, 1L, 3L, 1L).flatMap { saved(it..it) }
        val queue = restore(SavedQueue(songs, 2, 5_000, null, Player.REPEAT_MODE_OFF), 1, 3)!!
        assertEquals(listOf(1L, 1L, 3L, 1L), queue.ids())
        assertEquals(1 to 5_000L, queue.index to queue.positionMs)
    }

    @Test fun aReusedIdDoesNotBringBackAnotherSong() {
        val queue = SavedQueue(saved(1L..2L), 1, 5_000, null, Player.REPEAT_MODE_OFF)
        // Quét lại từ đầu: bài 1 giờ mang id 2, còn bài 2 mang id 7.
        val library = LibraryIndex(listOf(track(1).copy(id = 2), track(2).copy(id = 7)))
        val restored = queue.restoreFrom(library)!!
        assertEquals(listOf(2L, 7L), restored.ids())
        assertEquals(1, restored.index)
    }

    @Test fun aPositionPastTheEndStartsTheSongAgain() {
        val queue = SavedQueue(saved(1L..1L), 0, 180_000, null, Player.REPEAT_MODE_OFF)
        assertEquals(0L, restore(queue, 1)!!.positionMs)
    }
}
