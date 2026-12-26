package com.munmusic.app.collection

import androidx.room.withTransaction
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.library.vietnameseCollator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** [count] chỉ tính bài đang có trong thư viện. */
data class PlaylistInfo(val id: Long, val name: String, val count: Int)

/** Một bài đang thấy trong playlist; [rowId] phân biệt được hai lần thêm của cùng một bài. */
data class PlaylistEntry(val rowId: Long, val track: Track)

/**
 * Playlist và yêu thích. Bài đã rời thư viện vẫn nằm trong database nhưng bị ẩn, file quay lại thì hiện lại.
 *
 * Vị trí mà [remove] và [move] nhận là vị trí trong danh sách người dùng đang thấy, tức là không tính bài ẩn.
 * Vị trí ngoài danh sách thì không làm gì.
 */
class CollectionRepository(private val db: CollectionDb, private val library: StateFlow<LibraryIndex>) {
    private val dao = db.dao()

    /** Sắp theo tên kiểu tiếng Việt; trùng tên thì tạo trước đứng trước. */
    val playlists: Flow<List<PlaylistInfo>> = combine(dao.playlists(), dao.allRows(), library) { lists, rows, index ->
        val counts = rows.filter { index.trackByKey(it.trackKey) != null }.groupingBy { it.playlistId }.eachCount()
        val vietnamese = vietnameseCollator()
        lists.map { PlaylistInfo(it.id, it.name, counts[it.id] ?: 0) }
            .sortedWith { a, b -> vietnamese.compare(a.name, b.name) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** Mới đánh dấu đứng trước. */
    val favorites: Flow<List<Track>> = combine(dao.favoriteKeys(), library) { keys, index ->
        keys.mapNotNull(index::trackByKey)
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** Kể cả bài đang ẩn: nút tim của bài đang phát phải đúng khi file vừa rời thư viện. */
    val favoriteKeys: Flow<Set<String>> = dao.favoriteKeys().map { it.toSet() }

    fun entriesOf(playlistId: Long): Flow<List<PlaylistEntry>> =
        combine(dao.observeRows(playlistId), library) { rows, index -> visible(rows, index) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun tracksOf(playlistId: Long): Flow<List<Track>> =
        entriesOf(playlistId).map { entries -> entries.map { it.track } }

    suspend fun toggleFavorite(track: Track) = db.withTransaction {
        if (dao.deleteFavorite(track.key) == 0) dao.insert(FavoriteRow(trackKey = track.key))
    }

    suspend fun createPlaylist(name: String): Long = dao.insert(PlaylistRow(name = cleanName(name)))

    suspend fun rename(id: Long, name: String) = dao.rename(id, cleanName(name))

    suspend fun delete(id: Long) = dao.deletePlaylist(id)

    suspend fun add(id: Long, track: Track) = db.withTransaction {
        dao.insert(PlaylistTrackRow(playlistId = id, trackKey = track.key, position = dao.lastPosition(id) + 1))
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

    private fun visible(rows: List<PlaylistTrackRow>, index: LibraryIndex): List<PlaylistEntry> =
        rows.mapNotNull { row -> index.trackByKey(row.trackKey)?.let { PlaylistEntry(row.id, it) } }
}

private fun cleanName(name: String): String =
    name.trim().also { require(it.isNotEmpty()) { "Playlist name is blank" } }
