package com.munmusic.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackMenuTest {
    @Test fun onlyTheFirstTapCounts() {
        val tap = Once()
        var added = 0
        tap { added++ }
        tap { added++ }
        assertEquals(1, added)
    }
}
