package com.munmusic.app.ui.collection

import androidx.room.Room
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.playback.track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TryChangeTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), CollectionDb::class.java).build()
    private val repository = CollectionRepository(db, MutableStateFlow(LibraryIndex(listOf(track(1)))))

    @After fun close() = db.close()

    @Test fun aChangeThatWorksReportsSuccess() = runBlocking {
        assertTrue(repository.tryChange { toggleFavorite(track(1)) })
        assertEquals(listOf(track(1)), repository.favorites.first())
    }

    @Test fun aDatabaseErrorIsReportedInsteadOfThrown() = runBlocking {
        // Playlist không tồn tại: khóa ngoại từ chối.
        assertFalse(repository.tryChange { add(99, track(1)) })
    }

    @Test fun aStartedChangeFinishesWhenTheScreenGoesAway() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            repository.tryChange {
                started.complete(Unit)
                yield()
                toggleFavorite(track(1))
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(listOf(track(1)), repository.favorites.first())
    }
}
