package com.munmusic.app.playback

import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.munmusic.app.library.Track
import com.munmusic.app.lyrics.LyricMoment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class ArtProviderTest {
    private val app = RuntimeEnvironment.getApplication()
    private val song = track(5).copy(fileVersion = "17-900")
    private val uri = artUri(song)

    private var caller = "com.android.systemui"
    private val lyricCovers = LyricCovers { null }
    private val lyricUri = runBlocking { lyricCovers.draw(song, LyricMoment("A", null, listOf("B"), null)) }

    private fun provider(waitMs: Long = 5_000, cover: suspend (Track) -> Bitmap?) =
        ArtProvider({ id -> song.takeIf { it.id == id } }, cover, lyricCovers::find, { caller }, waitMs)
            .apply { attachInfo(app, ProviderInfo().apply { authority = ART_AUTHORITY; exported = true }) }

    private val provider = provider { Bitmap.createBitmap(1000, 600, Bitmap.Config.ARGB_8888) }

    private fun refused(provider: ArtProvider, uri: Uri, mode: String = "r") {
        assertThrows("$uri $mode", FileNotFoundException::class.java) { provider.openFile(uri, mode) }
    }

    private fun ArtProvider.read(uri: Uri) = ParcelFileDescriptor.AutoCloseInputStream(openFile(uri, "r")).use { it.readBytes() }

    private fun leftovers() = app.cacheDir.walk().filter(File::isFile).toList()

    @Test fun aSongsCoverIsASmallJpeg() {
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri, "r")).use { it.readBytes() }
        assertEquals(listOf(0xFF, 0xD8, 0xFF), bytes.take(3).map { it.toInt() and 0xFF })
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        assertEquals(512 to 307, size.outWidth to size.outHeight)
        assertEquals("image/jpeg", provider.getType(uri))
        // Windows không cho xóa file đang mở như Android, nên trên PC Windows bước này không kiểm được.
        if (File.separatorChar == '/') assertEquals("nothing stays on disk", emptyList<File>(), leftovers())
    }

    @Test fun onlyTheCarGetsTheLyrics() {
        val real = provider.read(uri)
        assertArrayEquals("the phone keeps the cover", real, provider.read(lyricUri))
        caller = "com.google.android.projection.gearhead"
        assertArrayEquals(lyricCovers.find(lyricUri), provider.read(lyricUri))
        assertArrayEquals("other covers", real, provider.read(uri))
        repeat(3) { runBlocking { lyricCovers.draw(song, LyricMoment("line $it", null, emptyList(), null)) } }
        assertArrayEquals("a picture that is gone", real, provider.read(lyricUri))
        assertEquals("image/jpeg", provider.getType(lyricUri))
    }

    @Test fun onlySongsOfTheLibraryAreServed() {
        for (path in listOf(
            "", "/", "/track", "/track/", "/track/x", "/track/99", "/track/-1", "/track/5/1/2", "/5", "/other/5",
            "/track/5/../../../etc/hosts", "/track/..%2F5", "/track/99999999999999999999", "/track/5?x=1", "/track/5#x",
            "/lyrics", "/lyrics/a", "/lyrics/a/track", "/lyrics/a/track/99", "/lyrics/a/lyrics/a/track/5", "/lyrics/a/track/5/1/2",
        )) refused(provider, Uri.parse("content://$ART_AUTHORITY$path"))
        assertNull(provider.getType(Uri.parse("content://$ART_AUTHORITY/track/x")))
    }

    @Test fun nothingCanBeWritten() {
        for (mode in listOf("w", "rw", "rwt", "wa", "wt", "", "rubbish")) refused(provider, uri, mode)
        assertThrows(UnsupportedOperationException::class.java) { provider.insert(uri, ContentValues()) }
        assertThrows(UnsupportedOperationException::class.java) { provider.update(uri, ContentValues(), null, null) }
        assertThrows(UnsupportedOperationException::class.java) { provider.delete(uri, null, null) }
        val opened = provider.openFile(uri, "r")
        assertThrows(java.io.IOException::class.java) {
            ParcelFileDescriptor.AutoCloseOutputStream(opened).use { it.write(1) }
        }
    }

    @Test fun nothingCanBeQueried() = assertNull(provider.query(uri, null, null, null, null))

    @Test fun aSongWithoutCoverIsNotFound() {
        refused(provider { null }, uri)
        refused(provider { throw IllegalStateException("broken picture") }, uri)
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun aSlowCoverGivesUp() = refused(provider(waitMs = 50) { awaitCancellation() }, uri)

    @Test fun aScreenOfCoversLoadsAndTheRestIsRefusedAtOnce() {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val open = CountDownLatch(1)
        val slow = provider {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            withContext(Dispatchers.IO) { open.await() }
            running.decrementAndGet()
            Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        }
        val served = AtomicInteger()
        val screen = List(12) { thread { slow.openFile(uri, "r").close(); served.incrementAndGet() } }
        val end = System.currentTimeMillis() + 500
        while (System.currentTimeMillis() < end) Thread.sleep(10)
        val started = System.currentTimeMillis()
        repeat(5) { refused(slow, uri) }
        assertTrue("refused at once", System.currentTimeMillis() - started < 1_000)
        open.countDown()
        screen.forEach { it.join(10_000) }
        assertEquals(12, served.get())
        assertEquals("read at once", 4, most.get())
        slow.openFile(uri, "r").close()
    }

    @Test fun theProviderIsDeclaredReadableForOtherApps() {
        val info = app.packageManager.resolveContentProvider(ART_AUTHORITY, 0)
        assertNotNull(info)
        assertTrue(info!!.exported)
        assertFalse(info.grantUriPermissions)
        assertEquals(ArtProvider::class.java.name, info.name)
    }

    /** Provider chạy trước khi Application tạo xong, hoặc trong app thử: từ chối chứ không sập. */
    @Test fun withoutTheAppNothingIsServed() {
        val bare = ArtProvider().apply { attachInfo(app, ProviderInfo().apply { authority = ART_AUTHORITY }) }
        refused(bare, uri)
    }
}
