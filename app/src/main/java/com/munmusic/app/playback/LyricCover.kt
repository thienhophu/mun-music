package com.munmusic.app.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.library.Track
import com.munmusic.app.lyrics.LyricMoment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Objects

/** Cạnh của ảnh có lyric. */
internal const val LYRIC_COVER_PX = 800

/**
 * Chỗ đặt chữ. Thẻ nhỏ trên xe chỉ hiện khoảng 58% ở giữa ảnh theo chiều ngang, và đặt tên bài cùng các nút đè lên phần dưới.
 */
private const val TEXT_WIDTH = 424
private const val TEXT_TOP = 84f
private const val TEXT_BOTTOM = 610f

/** Xe phủ thêm một lớp xám lên ảnh, nên nền phải thật tối và chữ thật to thì mới đọc được. */
private val DIM = Color.argb(205, 0, 0, 0)
private const val LINE_PX = 50f
private const val NEXT_PX = 34f
private val NEXT_COLOR = Color.rgb(190, 190, 190)
private const val MAX_NEXT = 4

private const val LYRICS = "lyrics"

/** Vài ảnh gần nhất: xe có thể hỏi ảnh của câu vừa qua. */
private const val KEPT = 3

/** Đổi khi cách vẽ đổi: xe giữ ảnh theo địa chỉ, qua cả lần cập nhật app. */
private const val STYLE = 1

/** Địa chỉ ảnh bìa thật của [uri], là chính nó khi không phải địa chỉ ảnh có lyric. */
internal fun realCover(uri: Uri): Uri {
    val path = uri.pathSegments
    if (path.firstOrNull() != LYRICS) return uri
    return uri.buildUpon().path(null).apply { path.drop(2).forEach(::appendPath) }.build()
}

/**
 * Ảnh bìa có câu đang hát và vài câu kế tiếp, cho thẻ nhỏ trên xe. Địa chỉ đổi đúng khi chữ đổi. [ArtProvider] chỉ đưa ảnh
 * này cho xe; mọi nơi khác hỏi cùng địa chỉ thì nhận ảnh bìa thật.
 */
internal class LyricCovers(private val readCover: suspend (Track) -> Bitmap?) {
    private class Picture(val uri: Uri, val jpeg: ByteArray)

    @Volatile private var pictures = emptyList<Picture>()

    /** Ảnh bìa của bài đang vẽ, để không đọc lại mỗi câu. */
    private var cover: Pair<Uri, Bitmap?>? = null

    fun find(uri: Uri): ByteArray? = pictures.firstOrNull { it.uri == uri }?.jpeg

    /** Mỗi lúc một lần gọi. */
    suspend fun draw(track: Track, moment: LyricMoment): Uri = withContext(Dispatchers.Default) {
        val real = artUri(track)
        val next = moment.upcoming.take(MAX_NEXT)
        val words = Integer.toHexString(Objects.hash(STYLE, moment.current, next))
        val uri = real.buildUpon().path(null).appendPath(LYRICS).appendPath(words)
            .apply { real.pathSegments.forEach(::appendPath) }
            .build()
        if (find(uri) == null) {
            val behind = cover?.takeIf { it.first == real } ?: (real to readCover(track)).also { cover = it }
            pictures = (pictures + Picture(uri, paint(behind.second, moment.current, next))).takeLast(KEPT)
        }
        uri
    }

    private fun paint(cover: Bitmap?, current: String?, next: List<String>): ByteArray {
        val picture = createBitmap(LYRIC_COVER_PX, LYRIC_COVER_PX)
        val canvas = Canvas(picture)
        canvas.drawColor(Color.BLACK)
        cover?.let { canvas.drawBitmap(it, it.middle(), Rect(0, 0, LYRIC_COVER_PX, LYRIC_COVER_PX), Paint(Paint.FILTER_BITMAP_FLAG)) }
        canvas.drawColor(DIM)
        var y = TEXT_TOP
        /** false khi hết chỗ. */
        fun write(text: String, size: Float, color: Int, maxLines: Int): Boolean {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = size
            paint.color = color
            paint.typeface = Typeface.DEFAULT_BOLD
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, TEXT_WIDTH)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (y + layout.height > TEXT_BOTTOM) return false
            canvas.withTranslation((LYRIC_COVER_PX - TEXT_WIDTH) / 2f, y) { layout.draw(this) }
            y += layout.height + size / 2
            return true
        }
        current?.let { write(it, LINE_PX, Color.WHITE, maxLines = 5) }
        next.all { write(it, NEXT_PX, NEXT_COLOR, maxLines = 3) }
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}

/** Phần vuông lớn nhất ở giữa. */
private fun Bitmap.middle(): Rect {
    val side = minOf(width, height)
    val left = (width - side) / 2
    val top = (height - side) / 2
    return Rect(left, top, left + side, top + side)
}

/**
 * Media3 lấy ảnh cho thông báo và màn hình khóa qua đây: luôn là ảnh bìa thật. Địa chỉ không đổi theo câu nên [loader] chỉ
 * đọc một lần mỗi bài.
 */
@UnstableApi
internal class RealCoverLoader(private val loader: BitmapLoader) : BitmapLoader by loader {
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = loader.loadBitmap(realCover(uri))

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        val uri = metadata.artworkUri ?: return loader.loadBitmapFromMetadata(metadata)
        return loader.loadBitmapFromMetadata(metadata.buildUpon().setArtworkUri(realCover(uri)).build())
    }
}
