package com.munmusic.app.transfer

import com.munmusic.app.collection.PlaylistContents
import com.munmusic.app.collection.PlaylistEntry
import com.munmusic.app.library.Track
import java.util.concurrent.atomic.AtomicLong

internal fun fakeTrack(id: Long, title: String, artist: String) =
    Track(id, "content://$id", title, artist, "", 0, 0, (60 + id % 300) * 1000, "Music/", "$id.mp3")

/** Thư viện và playlist trong bộ nhớ, cho server chạy trên PC. */
class FakeMusic(songs: List<Pair<String, String>> = emptyList()) : PhoneMusic {
    @Volatile var tracks = songs.mapIndexed { i, (title, artist) -> fakeTrack(i + 1L, title, artist) }
    @Volatile var lists = emptyList<PlaylistContents>()
    private val rows = AtomicLong()

    override suspend fun tracks() = tracks
    override suspend fun playlists() = lists

    @Synchronized private fun change(id: Long, edit: (List<PlaylistEntry>) -> List<PlaylistEntry>) {
        check(lists.any { it.id == id }) { "No such playlist" }
        lists = lists.map { if (it.id == id) it.copy(entries = edit(it.entries)) else it }
    }

    override suspend fun create(name: String): Long {
        val id = lists.size + 1L
        lists = lists + PlaylistContents(id, name, emptyList())
        return id
    }

    override suspend fun add(playlistId: Long, trackIds: List<Long>) = change(playlistId) { entries ->
        entries + trackIds.mapNotNull { id -> tracks.find { it.id == id } }.map { PlaylistEntry(rows.incrementAndGet(), it) }
    }

    override suspend fun remove(playlistId: Long, rowIds: List<Long>) = change(playlistId) { entries ->
        entries.filter { it.rowId !in rowIds }
    }

    override suspend fun move(playlistId: Long, rowId: Long, to: Int) = change(playlistId) { entries ->
        val row = entries.single { it.rowId == rowId }
        (entries - row).toMutableList().apply { add(to, row) }
    }
}
