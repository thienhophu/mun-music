package com.munmusic.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioAccessStateTest {
    private var grants = 0

    private fun AudioAccessState.resume(granted: Boolean) = update(granted) { grants++ }

    @Test fun newGrantFiresOnceEvenWhenTheScreenResumesAgain() {
        val state = AudioAccessState(granted = false)
        state.resume(granted = false)
        assertEquals(0, grants)
        // Hộp xin quyền đóng lại gây hai lần kiểm: kết quả của hộp và ON_RESUME.
        repeat(3) { state.resume(granted = true) }
        assertEquals(1, grants)
        assertTrue(state.granted)
    }

    @Test fun accessThatWasAlreadyThereDoesNotFire() {
        AudioAccessState(granted = true).resume(granted = true)
        assertEquals(0, grants)
    }

    @Test fun grantingAgainAfterLosingAccessFiresAgain() {
        val state = AudioAccessState(granted = true)
        state.resume(granted = false)
        assertFalse(state.granted)
        state.resume(granted = true)
        assertEquals(1, grants)
    }

    @Test fun firstVisitAsksByItself() {
        val state = AudioAccessState(granted = false)
        assertTrue(state.shouldAskOnEntry(canAskAgain = false))
        assertEquals(AccessAction.AskPermission, state.buttonAction(canAskAgain = false))
    }

    @Test fun entryDoesNotAskWhenGrantedOrAlreadyAsked() {
        assertFalse(AudioAccessState(granted = true).shouldAskOnEntry(canAskAgain = false))
        assertFalse(AudioAccessState(granted = false, asked = true).shouldAskOnEntry(canAskAgain = false))
    }

    @Test fun deniedOnceWaitsForTheButtonThenShowsTheDialog() {
        for (asked in listOf(false, true)) {
            val state = AudioAccessState(granted = false, asked = asked)
            assertFalse(state.shouldAskOnEntry(canAskAgain = true))
            assertEquals(AccessAction.AskPermission, state.buttonAction(canAskAgain = true))
        }
    }

    @Test fun blockedOpensSettings() {
        val state = AudioAccessState(granted = false, asked = true)
        assertEquals(AccessAction.OpenSettings, state.buttonAction(canAskAgain = false))
    }
}
