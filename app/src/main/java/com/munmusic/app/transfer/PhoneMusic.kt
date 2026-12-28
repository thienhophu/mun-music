package com.munmusic.app.transfer

import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.collection.PlaylistContents
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.Track

/** Nhạc và playlist trên điện thoại mà trang web xem và sắp xếp. Không có cách nào xóa file nhạc từ đây. */
interface PhoneMusic {
    suspend fun tracks(): List<Track>
    suspend fun playlists(): List<PlaylistContents>
    suspend fun create(name: String): Long

    /** Thêm vào cuối, theo đúng thứ tự của [trackIds]. Bài không còn trên máy thì bị bỏ qua. */
    suspend fun add(playlistId: Long, trackIds: List<Long>)
    suspend fun remove(playlistId: Long, rowIds: List<Long>)
    suspend fun move(playlistId: Long, rowId: Long, to: Int)
}

/** [onUse] được gọi mỗi lần trang web dùng tới, để phần nhận nhạc không tự tắt lúc đang sắp xếp. */
internal class AppMusic(
    private val library: LibraryRepository,
    private val collection: CollectionRepository,
    private val onUse: () -> Unit,
) : PhoneMusic {
    override suspend fun tracks(): List<Track> {
        onUse()
        return library.awaitLoaded().tracks
    }

    override suspend fun playlists() = collection.contents()

    override suspend fun create(name: String): Long {
        onUse()
        return collection.createPlaylist(name)
    }

    override suspend fun add(playlistId: Long, trackIds: List<Long>) {
        onUse()
        val index = library.awaitLoaded()
        collection.addAll(playlistId, trackIds.mapNotNull(index::track))
    }

    override suspend fun remove(playlistId: Long, rowIds: List<Long>) {
        onUse()
        collection.removeEntries(playlistId, rowIds)
    }

    override suspend fun move(playlistId: Long, rowId: Long, to: Int) {
        onUse()
        collection.moveEntryTo(playlistId, rowId, to)
    }
}

/** `{"songs":[...],"playlists":[...]}`; thiếu [tracks] thì không có `songs`, thiếu [created] thì không có `created`. */
internal fun musicJson(playlists: List<PlaylistContents>, tracks: List<Track>? = null, created: Long? = null) = buildString {
    append('{')
    if (created != null) append("\"created\":").append(created).append(',')
    if (tracks != null) {
        append("\"songs\":")
        list(tracks) {
            append("{\"id\":").append(it.id)
            field("title", it.title)
            field("artist", it.artist)
            field("album", it.album)
            field("folder", it.relativePath)
            field("file", it.displayName)
            append(",\"ms\":").append(it.durationMs).append('}')
        }
        append(',')
    }
    append("\"playlists\":")
    list(playlists) { playlist ->
        append("{\"id\":").append(playlist.id)
        field("name", playlist.name)
        append(",\"entries\":")
        list(playlist.entries) { append('[').append(it.rowId).append(',').append(it.track.id).append(']') }
        append('}')
    }
    append('}')
}

private inline fun <T> StringBuilder.list(items: List<T>, each: (T) -> Unit) {
    append('[')
    items.forEachIndexed { i, item ->
        if (i > 0) append(',')
        each(item)
    }
    append(']')
}

private fun StringBuilder.field(name: String, value: String) {
    append(",\"").append(name).append("\":\"")
    for (c in value) {
        when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u00").append(c.code.toString(16).padStart(2, '0'))
            else -> append(c)
        }
    }
    append('"')
}
