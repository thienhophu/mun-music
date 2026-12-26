package com.munmusic.app.collection

import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.playback.track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Dùng đúng [CollectionDb.open] của app, ghi ra file thật rồi mở lại như khi khởi động lại app. */
@RunWith(RobolectricTestRunner::class)
class CollectionPersistenceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val library = MutableStateFlow(LibraryIndex(listOf(track(1, "a"), track(2, "b"))))

    private fun <T> session(block: suspend CollectionRepository.() -> T): T {
        val db = CollectionDb.open(context)
        return try {
            runBlocking { CollectionRepository(db, library).block() }
        } finally {
            db.close()
        }
    }

    @Test fun playlistsOrderAndFavoritesSurviveReopening() {
        val id = session {
            val id = createPlaylist("Mix")
            add(id, track(1, "a"))
            add(id, track(2, "b"))
            move(id, 0, 1)
            toggleFavorite(track(2, "b"))
            id
        }
        session {
            assertEquals(listOf(PlaylistInfo(id, "Mix", 2)), playlists.first())
            assertEquals(listOf("b", "a"), entriesOf(id).first().map { it.track.title })
            assertEquals(listOf("b"), favorites.first().map { it.title })
        }
    }
}
