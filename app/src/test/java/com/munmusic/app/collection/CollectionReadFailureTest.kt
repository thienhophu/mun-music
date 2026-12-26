package com.munmusic.app.collection

import android.database.sqlite.SQLiteDatabase
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.playback.track
import com.munmusic.app.ui.collection.tryChange
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog

/** File database mang phiên bản mới hơn app và không có migration: Room từ chối mở. */
@RunWith(RobolectricTestRunner::class)
class CollectionReadFailureTest {
    private val context = RuntimeEnvironment.getApplication()
    private val song = track(1, "a")
    private val library = MutableStateFlow(LibraryIndex(listOf(song)))

    private fun <T> session(block: suspend CollectionRepository.() -> T): T {
        val db = CollectionDb.open(context)
        return try {
            runBlocking { CollectionRepository(db, library).block() }
        } finally {
            db.close()
        }
    }

    private fun setSchemaVersion(version: Int) =
        SQLiteDatabase.openDatabase(context.getDatabasePath("collection.db").path, null, 0).use { it.version = version }

    private fun <T> withUnreadableDatabase(block: suspend CollectionRepository.() -> T): T {
        session {
            val id = createPlaylist("Mix")
            add(id, song)
            toggleFavorite(song)
        }
        setSchemaVersion(9)
        return session(block)
    }

    @Test fun aHealthyDatabaseReportsNoFailure() = session {
        assertEquals(emptyList<PlaylistInfo>(), playlists.first())
        assertEquals(emptySet<Read>(), readFailures.value)
    }

    @Test fun everyReadEmitsNothingToShowAndSaysItFailed() = withUnreadableDatabase {
        assertEquals(emptyList<PlaylistInfo>(), playlists.first())
        assertEquals(emptyList<Any>(), favorites.first())
        assertEquals(emptySet<String>(), favoriteKeys.first())
        assertNull("unknown is not empty", knownFavoriteKeys.first())
        assertEquals(emptyList<PlaylistEntry>(), entriesOf(1).first())
        assertEquals(Read.entries.toSet(), readFailures.value)
    }

    @Test fun theCauseIsLogged() {
        ShadowLog.clear()
        withUnreadableDatabase { playlists.first() }
        assertTrue(ShadowLog.getLogsForTag("Collection").any { it.throwable?.message.orEmpty().contains("migration") })
    }

    @Test fun aChangeFailsWithoutThrowing() = withUnreadableDatabase {
        assertFalse(tryChange { toggleFavorite(song) })
    }

    @Test fun nothingIsWiped() {
        withUnreadableDatabase {
            playlists.first()
            favorites.first()
        }
        setSchemaVersion(1)
        session {
            assertEquals(listOf("Mix" to 1), playlists.first().map { it.name to it.count })
            assertEquals(listOf(song), favorites.first())
        }
    }
}
