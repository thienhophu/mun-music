package com.munmusic.app.transfer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class LaunchAfterTest {
    /** Bật, tắt, bật, tắt, bật thật nhanh: lần đầu còn giữ cổng thì lần cuối chưa được chạy. */
    @Test fun aRunCancelledWhileWaitingStillHoldsBackTheNextOne() = runBlocking(Dispatchers.Default) {
        val log = CopyOnWriteArrayList<String>()
        val cleaned = CompletableDeferred<Unit>()
        val first = launchAfter(null) {
            try {
                log += "first"
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { cleaned.await() }
                log += "cleaned"
            }
        }
        while (log.isEmpty()) yield()
        first.cancel()
        val second = launchAfter(first) { log += "second" }
        delay(50)
        second.cancel()
        val third = launchAfter(second) { log += "third" }
        delay(200)
        cleaned.complete(Unit)
        third.join()
        assertEquals(listOf("first", "cleaned", "third"), log)
    }
}
