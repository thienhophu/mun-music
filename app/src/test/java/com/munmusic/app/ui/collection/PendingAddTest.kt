package com.munmusic.app.ui.collection

import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.playback.track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingAddTest {
    private val index = LibraryIndex(listOf(track(1)))

    @Test fun aSongInTheLibraryStaysChosen() = assertEquals(1L, pendingAdd(1, index, loaded = true))

    @Test fun aMissingSongIsForgottenOnceTheLibraryIsLoaded() = assertNull(pendingAdd(2, index, loaded = true))

    @Test fun nothingIsForgottenWhileTheFirstScanRuns() =
        assertEquals(2L, pendingAdd(2, LibraryIndex(emptyList()), loaded = false))

    @Test fun nothingChosenStaysNothing() = assertNull(pendingAdd(null, index, loaded = true))
}
