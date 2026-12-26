package com.munmusic.app.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicReference

/** Tăng khi đổi cách ghi file; file của phiên bản khác bị bỏ qua. */
private const val FORMAT = 1

/** [key] là [Track.key]: MediaStore có thể cấp [id] cũ cho bài khác. */
internal data class SavedSong(val id: Long, val key: String)

/** [order] là vị trí các bài theo thứ tự trộn, null khi không trộn. */
internal data class SavedQueue(
    val songs: List<SavedSong>,
    val index: Int,
    val positionMs: Long,
    val order: List<Int>?,
    val repeatMode: Int,
)

/** Hàng chờ dựng lại từ bản lưu, chỉ gồm bài đang có trong thư viện. */
internal class RestoredQueue(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
    val order: List<Int>?,
    val repeatMode: Int,
)

/**
 * Bỏ các bài đã rời thư viện mà vẫn đứng ở đúng bài đang nghe. Chính bài đó không còn thì đứng ở bài kế theo thứ tự
 * phát, từ đầu bài. Không còn bài nào thì null.
 */
internal fun SavedQueue.restoreFrom(library: LibraryIndex): RestoredQueue? {
    val found = songs.map { song -> library.track(song.id)?.takeIf { it.key == song.key } ?: library.trackByKey(song.key) }
    val newIndex = IntArray(songs.size)
    val tracks = ArrayList<Track>(songs.size)
    found.forEachIndexed { i, track ->
        newIndex[i] = tracks.size
        if (track != null) tracks += track
    }
    if (tracks.isEmpty()) return null

    val playOrder = order ?: songs.indices.toList()
    val at = playOrder.indexOf(index)
    val start = playOrder.drop(at).firstOrNull { found[it] != null }
        ?: playOrder.take(at).last { found[it] != null }
    val length = found[start]?.durationMs ?: 0
    // File bị thay bằng bản ngắn hơn: vị trí cũ nằm ngoài bài.
    val keepsPosition = start == index && (length <= 0 || positionMs < length)
    return RestoredQueue(
        items = tracks.map { it.toMediaItem() },
        index = newIndex[start],
        positionMs = if (keepsPosition) positionMs else 0,
        order = order?.filter { found[it] != null }?.map { newIndex[it] },
        repeatMode = repeatMode,
    )
}

/** Hàng chờ lúc chụp. Chỉ giữ tham chiếu, để luồng chính không phải đổi từng bài. [items] trống là đã bị xóa hết. */
internal class QueueSnapshot(
    val items: List<MediaItem>,
    val index: Int = C.INDEX_UNSET,
    val positionMs: Long = 0,
    val order: List<Int>? = null,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
) {
    fun toSaved(): SavedQueue? {
        if (items.isEmpty()) return null
        return SavedQueue(items.map { it.toTrack() }.map { SavedSong(it.id, it.key) }, index, positionMs, order, repeatMode)
    }
}

/**
 * Giữ hàng chờ trong một file riêng của app. Sống cùng app, nên bản lưu lúc service tắt vẫn được ghi xong, và service
 * mới đọc được nó dù chưa kịp ghi.
 *
 * File không đọc được, hỏng hay của phiên bản khác thì coi như không có.
 */
class QueueStore(
    file: File,
    scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val file = file.toPath()
    private val unfinished = this.file.resolveSibling("${file.name}.new")

    /** Bản mới nhất, cho tới khi đã nằm trong file. */
    private val pending = AtomicReference<QueueSnapshot?>()

    /** Chỉ bản mới nhất đáng ghi. */
    private val writes = Channel<QueueSnapshot>(Channel.CONFLATED)

    init {
        scope.launch(ioDispatcher) {
            for (snapshot in writes) if (write(snapshot.toSaved())) pending.compareAndSet(snapshot, null)
        }
    }

    /** Không còn gì chờ ghi. */
    internal val isWritten get() = pending.get() == null

    internal fun save(snapshot: QueueSnapshot) {
        pending.set(snapshot)
        writes.trySend(snapshot)
    }

    internal suspend fun load(): SavedQueue? = withContext(ioDispatcher) {
        val latest = pending.get()
        if (latest != null) latest.toSaved() else read()
    }

    /** Ghi ra file tạm rồi đổi tên, để mất điện giữa chừng vẫn còn bản cũ. Không dùng AtomicFile: nó giấu lỗi đổi tên. */
    private fun write(queue: SavedQueue?): Boolean = try {
        if (queue == null) {
            Files.deleteIfExists(file)
        } else {
            FileOutputStream(unfinished.toFile()).use {
                it.write(queue.toBytes())
                it.fd.sync()
            }
            Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (e: IOException) {
        Log.w("QueueStore", "Could not save the queue", e)
        false
    }

    private fun read(): SavedQueue? = try {
        Files.newInputStream(file).buffered().use { readQueue(DataInputStream(it)) }
    } catch (_: NoSuchFileException) {
        null
    } catch (e: Exception) {
        Log.w("QueueStore", "Ignored an unreadable queue", e)
        null
    }
}

private fun SavedQueue.toBytes(): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).apply {
        writeInt(FORMAT)
        writeInt(index)
        writeLong(positionMs)
        writeInt(repeatMode)
        writeBoolean(order != null)
        writeInt(songs.size)
        songs.forEach {
            writeLong(it.id)
            writeUTF(it.key)
        }
        order?.forEach(::writeInt)
    }
    return bytes.toByteArray()
}

/** Ném lỗi khi có gì không hợp lý: trình phát sẽ văng nếu nhận vị trí hay thứ tự trộn sai. */
private fun readQueue(input: DataInputStream): SavedQueue {
    val format = input.readInt()
    require(format == FORMAT) { "format $format" }
    val index = input.readInt()
    val positionMs = input.readLong()
    val repeatMode = input.readInt()
    val shuffled = input.readBoolean()
    val count = input.readInt()
    require(index in 0 until count) { "index $index of $count" }
    require(positionMs >= 0) { "position $positionMs" }
    require(repeatMode in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL) { "repeat mode $repeatMode" }
    // Không cấp sẵn chỗ theo count: số đó có thể sai.
    val songs = ArrayList<SavedSong>()
    repeat(count) { songs += SavedSong(input.readLong(), input.readUTF()) }
    val order = if (shuffled) List(count) { input.readInt() } else null
    require(order == null || order.toSet() == songs.indices.toSet()) { "shuffle order" }
    require(input.read() == -1) { "extra bytes" }
    return SavedQueue(songs, index, positionMs, order, repeatMode)
}
