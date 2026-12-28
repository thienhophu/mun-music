package com.munmusic.app.collection

import android.util.Log
import androidx.room.withTransaction
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.library.vietnameseCollator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Một thứ được đọc từ database, để giao diện biết cái nào đọc không được. */
enum class Read { Playlists, Favorites, FavoriteKeys, Entries }

/** [count] chỉ tính bài đang có trong thư viện. */
data class PlaylistInfo(val id: Long, val name: String, val count: Int)

/** Một bài đang thấy trong playlist; [rowId] phân biệt được hai lần thêm của cùng một bài. */
data class PlaylistEntry(val rowId: Long, val track: Track)

/** Một playlist cùng các bài đang thấy trong đó, đúng thứ tự. */
data class PlaylistContents(val id: Long, val name: String, val entries: List<PlaylistEntry>)

/**
 * Playlist và yêu thích. Bài đã rời thư viện vẫn nằm trong database nhưng bị ẩn, file quay lại thì hiện lại.
 *
 * Vị trí mà [remove] và [move] nhận là vị trí trong danh sách người dùng đang thấy, tức là không tính bài ẩn.
 * Vị trí ngoài danh sách thì không làm gì.
 *
 * Đọc database lỗi thì flow không ném: nó ghi log, phát giá trị rỗng và đánh dấu trong [readFailures]. Nơi nào định
 * báo "chưa có gì" phải xem đánh dấu này trước. App không tự xóa hay tạo lại database, nhưng
 * file hỏng về mặt vật lý thì Android xóa: Room không đổi cách xử lý mặc định đó. Bản sao lưu của Android là chỗ dựa.
 *
 * Nơi còn theo dõi thì flow tự đọc lại sau mỗi khoảng trong [retryDelaysMs] rồi thôi; đọc được thì đánh dấu mất.
 */
class CollectionRepository(
    private val db: CollectionDb,
    private val library: StateFlow<LibraryIndex>,
    private val retryDelaysMs: List<Long> = listOf(2_000, 10_000, 60_000),
) {
    private val dao = db.dao()

    private val failures = MutableStateFlow(emptySet<Read>())
    val readFailures: StateFlow<Set<Read>> = failures.asStateFlow()

    /** Sắp theo tên kiểu tiếng Việt; trùng tên thì tạo trước đứng trước. */
    val playlists: Flow<List<PlaylistInfo>> = combine(dao.playlists(), dao.allRows(), library) { lists, rows, index ->
        val counts = rows.filter { index.trackByKey(it.trackKey) != null }.groupingBy { it.playlistId }.eachCount()
        val vietnamese = vietnameseCollator()
        lists.map { PlaylistInfo(it.id, it.name, counts[it.id] ?: 0) }
            .sortedWith { a, b -> vietnamese.compare(a.name, b.name) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default).guarded(Read.Playlists, emptyList())

    /** Mới đánh dấu đứng trước. */
    val favorites: Flow<List<Track>> = combine(dao.favoriteKeys(), library) { keys, index ->
        keys.mapNotNull(index::trackByKey)
    }.distinctUntilChanged().flowOn(Dispatchers.Default).guarded(Read.Favorites, emptyList())

    /**
     * Kể cả bài đang ẩn: nút tim của bài đang phát phải đúng khi file vừa rời thư viện. null là đọc không được, khác với
     * không có bài yêu thích nào.
     */
    val knownFavoriteKeys: Flow<Set<String>?> =
        dao.favoriteKeys().map<_, Set<String>?> { it.toSet() }.guarded(Read.FavoriteKeys, null)

    /** Như [knownFavoriteKeys], đọc không được thì trống. */
    val favoriteKeys: Flow<Set<String>> = knownFavoriteKeys.map { it.orEmpty() }

    fun entriesOf(playlistId: Long): Flow<List<PlaylistEntry>> =
        combine(dao.observeRows(playlistId), library) { rows, index -> visible(rows, index) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .guarded(Read.Entries, emptyList())

    /** Mọi playlist lúc này, cùng thứ tự với [playlists]. Khác với các flow, đọc không được thì ném lỗi. */
    suspend fun contents(): List<PlaylistContents> = withContext(Dispatchers.Default) {
        val (lists, rows) = db.withTransaction { dao.playlistsNow() to dao.allRowsNow() }
        val entries = rows.groupBy { it.playlistId }.mapValues { visible(it.value, library.value) }
        val vietnamese = vietnameseCollator()
        lists.map { PlaylistContents(it.id, it.name, entries[it.id].orEmpty()) }
            .sortedWith { a, b -> vietnamese.compare(a.name, b.name) }
    }

    suspend fun toggleFavorite(track: Track) = db.withTransaction {
        if (dao.deleteFavorite(track.key) == 0) dao.insert(FavoriteRow(trackKey = track.key))
    }

    suspend fun createPlaylist(name: String): Long = dao.insert(PlaylistRow(name = cleanName(name)))

    /** Một việc của người dùng nên một transaction: thêm không được thì playlist cũng không được tạo. */
    suspend fun addToNewPlaylist(name: String, track: Track): Long = db.withTransaction {
        createPlaylist(name).also { add(it, track) }
    }

    suspend fun rename(id: Long, name: String) = dao.rename(id, cleanName(name))

    suspend fun delete(id: Long) = dao.deletePlaylist(id)

    suspend fun add(id: Long, track: Track) = addAll(id, listOf(track))

    /** Thêm vào cuối theo đúng thứ tự, hoặc không thêm bài nào. */
    suspend fun addAll(id: Long, tracks: List<Track>) = db.withTransaction {
        val next = dao.lastPosition(id) + 1
        tracks.forEachIndexed { i, track ->
            dao.insert(PlaylistTrackRow(playlistId = id, trackKey = track.key, position = next + i))
        }
    }

    suspend fun remove(id: Long, position: Int) = db.withTransaction {
        val entry = visible(dao.rows(id), library.value).getOrNull(position)
        if (entry != null) dao.deleteRow(entry.rowId)
    }

    /**
     * Đưa bài ở vị trí [from] tới vị trí [to]. Các bài đang thấy đổi chỗ cho nhau trong đúng những [PlaylistTrackRow.position]
     * của chúng, nên bài ẩn không bị đụng tới và giữ nguyên chỗ.
     */
    suspend fun move(id: Long, from: Int, to: Int) = db.withTransaction {
        val index = library.value
        val shown = dao.rows(id).filter { index.trackByKey(it.trackKey) != null }
        if (from in shown.indices && to in shown.indices && from != to) {
            val reordered = shown.toMutableList().apply { add(to, removeAt(from)) }
            reordered.forEachIndexed { i, row ->
                if (row.position != shown[i].position) dao.setPosition(row.id, shown[i].position)
            }
        }
    }

    /**
     * Xóa đúng hàng [rowId] ([PlaylistEntry.rowId]). Menu mở lâu thì quét lại có thể đã làm vị trí đổi, nên vị trí chỉ
     * được tính lúc làm. Hàng không còn thấy thì không làm gì.
     */
    suspend fun removeEntry(id: Long, rowId: Long) = db.withTransaction {
        remove(id, positionOf(id, rowId))
    }

    /** Như [removeEntry], cho nhiều hàng. */
    suspend fun removeEntries(id: Long, rowIds: List<Long>) = db.withTransaction {
        val wanted = rowIds.toSet()
        visible(dao.rows(id), library.value).filter { it.rowId in wanted }.forEach { dao.deleteRow(it.rowId) }
    }

    /** Đưa hàng [rowId] tới vị trí [to] trong danh sách đang thấy. */
    suspend fun moveEntryTo(id: Long, rowId: Long, to: Int) = db.withTransaction {
        move(id, positionOf(id, rowId), to)
    }

    /** Dời hàng [rowId] đi [by] chỗ so với vị trí đang thấy lúc này. */
    suspend fun moveEntry(id: Long, rowId: Long, by: Int) = db.withTransaction {
        val from = positionOf(id, rowId)
        if (from >= 0) move(id, from, from + by)
    }

    /** -1 khi hàng không còn thấy. */
    private suspend fun positionOf(id: Long, rowId: Long): Int =
        visible(dao.rows(id), library.value).indexOfFirst { it.rowId == rowId }

    private fun <T> Flow<T>.guarded(read: Read, fallback: T): Flow<T> =
        onEach { failures.update { it - read } }.retryWhen { error, attempt ->
            if (error !is Exception) throw error
            // Giữ nguyên nguyên nhân trong log: thiếu migration phải nhìn thấy được.
            Log.w("Collection", "Could not read $read", error)
            failures.update { it + read }
            emit(fallback)
            val wait = retryDelaysMs.getOrNull(attempt.toInt())
            if (wait != null) delay(wait)
            wait != null
        }.catch { error -> if (error !is Exception) throw error }

    private fun visible(rows: List<PlaylistTrackRow>, index: LibraryIndex): List<PlaylistEntry> =
        rows.mapNotNull { row -> index.trackByKey(row.trackKey)?.let { PlaylistEntry(row.id, it) } }
}

private fun cleanName(name: String): String =
    name.trim().also { require(it.isNotEmpty()) { "Playlist name is blank" } }
