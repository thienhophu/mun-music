package com.munmusic.app.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.munmusic.app.lyrics.LyricMoment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricCoverTest {
    private val reads = mutableListOf<Long>()
    private var cover: Bitmap? = null
    private val covers = LyricCovers { track -> cover.also { reads += track.id } }
    private val song = track(1).copy(fileVersion = "17-900")

    private fun moment(current: String?, vararg upcoming: String) = LyricMoment(current, null, upcoming.toList(), null)
    private fun draw(moment: LyricMoment) = runBlocking { covers.draw(song, moment) }
    private fun picture(uri: Uri) = covers.find(uri)!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    private fun Bitmap.brightest(xs: IntRange, ys: IntRange) =
        ys.step(2).maxOf { y -> xs.step(2).maxOf { x -> Color.green(getPixel(x, y)) } }

    @Test fun theAddressFollowsTheWords() {
        val first = draw(moment("A", "B", "C"))
        assertEquals("the same words are drawn once", first, draw(moment("A", "B", "C")))
        assertNotEquals("the next line", first, draw(moment("B", "C")))
        assertNotEquals("a rest", first, draw(moment(null, "A", "B", "C")))
        assertNotEquals("another song", first, runBlocking { covers.draw(track(2), moment("A", "B", "C")) })
        assertEquals("the cover is read once per song", listOf(1L, 2L), reads)
    }

    @Test fun onlyTheLastPicturesAreKept() {
        val uris = (1..5).map { draw(moment("line $it")) }
        assertEquals(listOf(false, false, true, true, true), uris.map { covers.find(it) != null })
        assertNull(covers.find(artUri(song)))
    }

    @Test fun theAddressLeadsBackToTheRealCover() {
        assertEquals(artUri(song), realCover(draw(moment("A"))))
        assertEquals(artUri(track(2)), realCover(runBlocking { covers.draw(track(2), moment("A")) }))
        assertEquals(artUri(song), realCover(artUri(song)))
    }

    /** Thẻ nhỏ của xe cắt hai bên ảnh, và đặt tên bài đè lên phần dưới. */
    @Test fun wordsStayWhereTheCardShowsThem() {
        val long = "word ".repeat(80)
        val picture = picture(draw(moment(long, long, long)))
        assertEquals(800 to 800, picture.width to picture.height)
        assertTrue("the line is white", picture.brightest(188..611, 80..300) > 240)
        assertTrue("left", picture.brightest(0..180, 0..799) < 40)
        assertTrue("right", picture.brightest(620..799, 0..799) < 40)
        assertTrue("top", picture.brightest(0..799, 0..76) < 40)
        assertTrue("bottom", picture.brightest(0..799, 620..799) < 40)
    }

    @Test fun theCoverStaysVisibleBehindTheWords() {
        cover = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val behind = Color.green(picture(draw(moment("A"))).getPixel(20, 700))
        assertTrue("dimmed, not gone: $behind", behind in 30..80)
    }

    @Test fun aWideCoverIsCutNotSquashed() {
        // Trắng ở 200 px hai bên, đen ở phần vuông giữa.
        cover = Bitmap.createBitmap(1000, 600, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            for (y in 0 until 600) for (x in 200 until 800) setPixel(x, y, Color.BLACK)
        }
        assertTrue(picture(draw(moment("A"))).brightest(10..150, 650..790) < 20)
    }

    /** Thông báo và màn hình khóa của điện thoại lấy ảnh qua đây. */
    @Test fun theSessionKeepsTheRealCover() {
        val asked = mutableListOf<Uri>()
        val loader = RealCoverLoader(
            object : BitmapLoader {
                override fun supportsMimeType(mimeType: String) = true
                override fun decodeBitmap(data: ByteArray) = throw UnsupportedOperationException()
                override fun loadBitmap(uri: Uri) =
                    Futures.immediateFuture(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)).also { asked += uri }
            },
        )
        val lyric = draw(moment("A"))
        assertNotNull(loader.loadBitmapFromMetadata(MediaMetadata.Builder().setArtworkUri(lyric).build()))
        loader.loadBitmap(lyric)
        assertEquals(listOf(artUri(song), artUri(song)), asked)
        assertNull(loader.loadBitmapFromMetadata(MediaMetadata.EMPTY))
    }
}
