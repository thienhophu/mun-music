package com.munmusic.app.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadIdsTest {
    private val id = "0123456789abcdef"
    private val ids = UploadIds(10)

    private fun claim() = ids.claim(id, "a.mp3", 5) as UploadIds.Claim.Granted

    @Test fun onlyTheHolderCanGiveAnIdBack() {
        val old = claim()
        ids.release(old)
        val current = claim()

        ids.release(old)
        ids.saved(old, "old.mp3") { true }
        assertTrue(ids.claim(id, "a.mp3", 5) is UploadIds.Claim.Busy)
        assertFalse(current.finished.isCompleted)

        ids.saved(current, "a.mp3") { true }
        assertEquals("a.mp3", (ids.claim(id, "a.mp3", 5) as UploadIds.Claim.Saved).name)
    }

    @Test fun aDeletedFileIsForgottenOnlyOnce() {
        ids.saved(claim(), "a.mp3") { false }
        val deleted = ids.claim(id, "a.mp3", 5) as UploadIds.Claim.Saved
        assertFalse(deleted.isStillSaved())
        ids.forget(deleted)

        // Bản mới đã lưu dưới cùng mã đó thì lần quên đến muộn không được xóa nó.
        ids.saved(claim(), "a (1).mp3") { true }
        ids.forget(deleted)
        assertEquals("a (1).mp3", (ids.claim(id, "a.mp3", 5) as UploadIds.Claim.Saved).name)
    }
}
