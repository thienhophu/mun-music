package com.munmusic.app.ui

import android.graphics.Bitmap
import android.os.CancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
class CoverLoaderTest {
    private val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Test fun fileWithoutCoverIsReadOnlyOnce() = runBlocking {
        val asked = mutableListOf<String>()
        val covers = CoverLoader { uri, _, _ -> asked += uri; throw IOException("no art") }
        repeat(3) { assertNull(covers.load("a", 100)) }
        assertNull(covers.load("b", 100))
        assertEquals(listOf("a", "b"), asked)
    }

    @Test fun coverSizeIsBounded() = runBlocking {
        val sizes = mutableListOf<Int>()
        val covers = CoverLoader { _, size, _ -> sizes += size; bitmap }
        assertNotNull(covers.load("a", 120))
        covers.load("a", 9000)
        assertEquals(listOf(120, MAX_COVER_PX), sizes)
    }

    @Test fun neverReadsOnTheCallingThread() = runBlocking {
        val caller = Thread.currentThread()
        var reader: Thread? = null
        CoverLoader { _, _, _ -> reader = Thread.currentThread(); bitmap }.load("a", 100)
        assertTrue(reader != null && reader !== caller)
    }

    @Test fun scrollingAwayCancelsTheReadAndIsNotAFailure() = runBlocking {
        val started = CountDownLatch(1)
        var calls = 0
        val covers = CoverLoader { _, _, signal: CancellationSignal ->
            if (++calls == 1) {
                started.countDown()
                while (!signal.isCanceled) Thread.sleep(1)
                throw IOException("interrupted")
            }
            bitmap
        }
        val job = launch(Dispatchers.Default) { covers.load("a", 100) }
        started.await()
        job.cancel(CancellationException("scrolled away"))
        job.join()
        assertNotNull(covers.load("a", 100))
    }
}
