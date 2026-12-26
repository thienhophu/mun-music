package com.munmusic.app.ui

import com.munmusic.app.playback.track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FavoriteHeartTest {
    /** Chưa biết thì không có nút: bấm lúc đó sẽ bỏ mất bài yêu thích. */
    @Test fun theHeartWaitsForTheStoredValue() {
        assertNull(isFavorite(track(1), null))
        assertEquals(false, isFavorite(track(1), emptySet()))
        assertEquals(true, isFavorite(track(1), setOf(track(1).key)))
    }
}
