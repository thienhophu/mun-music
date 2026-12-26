package com.munmusic.app.ui

import android.graphics.Bitmap
import android.os.CancellationSignal
import coil3.request.Options
import com.munmusic.app.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    /** Người dùng thay file ở cùng địa chỉ: file mới có thể có ảnh. */
    @Test fun aReplacedFileIsReadAgain() = runBlocking {
        var hasCover = false
        val covers = CoverLoader { _, _, _ -> if (hasCover) bitmap else throw IOException("no art") }
        assertNull(covers.load("a", 100, fileVersion = "1"))
        hasCover = true
        assertNull(covers.load("a", 100, fileVersion = "1"))
        assertNotNull(covers.load("a", 100, fileVersion = "2"))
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

    @Test fun theCacheKeyChangesWithTheFile() {
        val context = RuntimeEnvironment.getApplication()
        val components = coverImageLoader(context).components
        fun key(version: String): String? {
            val track = Track(1, "content://a", "A", "B", "C", 1, 1, 1, "Music/", "a.mp3", fileVersion = version)
            return components.key(coverRequest(context, track).build().data, Options(context))
        }
        assertNotNull(key("1"))
        assertEquals(key("1"), key("1"))
        assertNotEquals(key("1"), key("2"))
    }
}
