package com.munmusic.app.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipPolicyTest {
    @Test fun skipsWhileSomeTrackMayStillPlay() {
        assertTrue(shouldSkip(consecutiveErrors = 1, queueSize = 3))
        assertTrue(shouldSkip(consecutiveErrors = 2, queueSize = 3))
    }

    @Test fun stopsWhenTheWholeQueueIsBroken() {
        assertFalse(shouldSkip(consecutiveErrors = 3, queueSize = 3))
        assertFalse(shouldSkip(consecutiveErrors = 1, queueSize = 1))
        assertFalse(shouldSkip(consecutiveErrors = 1, queueSize = 0))
    }
}
