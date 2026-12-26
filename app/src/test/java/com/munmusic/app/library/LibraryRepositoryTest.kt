package com.munmusic.app.library

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRepositoryTest {
    private fun track(title: String) = Track(
        id = 1, uri = "content://media/1", title = title, artist = "Ca sĩ", album = "Album", albumId = 1,
        trackNumber = 0, durationMs = 1000, relativePath = "Music/", displayName = "$title.mp3",
    )

    private fun TestScope.repository(changes: Flow<Unit> = emptyFlow(), scan: suspend () -> List<Track>) =
        LibraryRepository(scan, changes, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun LibraryRepository.titles() = index.value.tracks.map { it.title }

    @Test fun awaitLoadedWaitsForTheFirstScan() = runTest {
        val repository = repository { delay(1000); listOf(track("A")) }
        val loaded = async { repository.awaitLoaded() }
        advanceTimeBy(999)
        assertFalse(loaded.isCompleted)
        assertFalse(repository.loaded.value)
        assertEquals(listOf("A"), loaded.await().tracks.map { it.title })
        assertTrue(repository.loaded.value)
    }

    @Test fun refreshDuringAScanNeverLetsTheOlderResultWin() = runTest {
        var started = 0
        var running = 0
        val repository = repository {
            assertEquals("scans overlap", 1, ++running)
            val number = ++started
            delay(if (number == 1) 1000 else 10)
            running--
            listOf(track("scan $number"))
        }
        advanceTimeBy(100)
        repeat(5) { repository.refresh() }
        advanceTimeBy(5000)
        assertEquals(listOf("scan 2"), repository.titles())
        assertEquals("five refreshes are answered by one scan", 2, started)
    }

    @Test fun failedFirstScanStillFinishesLoadingAndLaterScansWork() = runTest {
        var allowed = false
        val repository = repository {
            if (!allowed) throw SecurityException("no permission")
            listOf(track("A"))
        }
        assertTrue(repository.awaitLoaded().tracks.isEmpty())
        allowed = true
        repository.refresh()
        runCurrent()
        assertEquals(listOf("A"), repository.titles())
    }

    @Test fun failedRescanKeepsTheLastLibrary() = runTest {
        var broken = false
        val repository = repository { if (broken) error("provider died") else listOf(track("A")) }
        repository.awaitLoaded()
        broken = true
        repository.refresh()
        runCurrent()
        assertEquals(listOf("A"), repository.titles())
    }

    @Test fun changesWithinHalfASecondCauseOneScan() = runTest {
        val changes = MutableSharedFlow<Unit>()
        var scans = 0
        repository(changes) { scans++; emptyList() }
        runCurrent()
        repeat(4) { changes.emit(Unit); advanceTimeBy(100) }
        assertEquals("only the first load so far", 1, scans)
        advanceTimeBy(5000)
        assertEquals(2, scans)
    }

    @Test fun constantChangesDoNotPostponeTheScanForever() = runTest {
        val changes = MutableSharedFlow<Unit>()
        var scans = 0
        repository(changes) { scans++; emptyList() }
        runCurrent()
        repeat(20) { changes.emit(Unit); advanceTimeBy(100) }
        assertTrue("scans while files keep arriving: $scans", scans in 3..6)
    }
}
