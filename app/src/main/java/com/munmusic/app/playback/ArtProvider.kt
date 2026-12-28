package com.munmusic.app.playback

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.graphics.scale
import com.munmusic.app.MunMusicApp
import com.munmusic.app.library.Track
import com.munmusic.app.ui.CoverLoader
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

const val ART_AUTHORITY = "com.munmusic.app.art"

/** Cạnh lớn nhất của ảnh bìa gửi ra ngoài app. */
internal const val MAX_ART_PX = 512

/**
 * Số ảnh được hỏi cùng lúc, tính cả đang chờ. Android dành khoảng 15 luồng để nhận lệnh từ app khác; phải còn chỗ cho
 * việc điều khiển nhạc. Xe và thông báo tải mỗi lúc vài ảnh.
 */
private const val MAX_CALLERS = 12
private const val JPEG_QUALITY = 85

/** App vẽ màn hình xe. Android tự kiểm tên app gọi, nên app khác không giả được. */
private const val ANDROID_AUTO = "com.google.android.projection.gearhead"
private const val JPEG = "image/jpeg"

/** Địa chỉ ảnh bìa của [track] mà app khác đọc được; đổi khi file đổi, để nơi nhận không giữ ảnh cũ. */
fun artUri(track: Track): Uri = Uri.Builder()
    .scheme(ContentResolver.SCHEME_CONTENT)
    .authority(ART_AUTHORITY)
    .appendPath("track")
    .appendPath(track.id.toString())
    .apply { if (track.fileVersion.isNotEmpty()) appendPath(track.fileVersion) }
    .build()

/**
 * Ảnh bìa cho màn hình xe và thông báo. App nào cũng gọi được, nên chỉ nhận đúng dạng [artUri], chỉ đọc, và chỉ trả
 * ảnh bìa đã thu nhỏ của bài có trong thư viện. Mọi thứ khác là [FileNotFoundException]. Địa chỉ của [LyricCovers] cũng là
 * ảnh bìa đó, trừ khi Android Auto hỏi.
 */
class ArtProvider internal constructor(
    private val findTrack: (suspend (Long) -> Track?)?,
    private val readCover: (suspend (Track) -> Bitmap?)?,
    private val findLyricCover: ((Uri) -> ByteArray?)?,
    private val caller: (() -> String?)?,
    private val waitMs: Long,
) : ContentProvider() {
    /** Android gọi hàm này. */
    constructor() : this(null, null, null, null, waitMs = 8_000)

    private val covers by lazy { CoverLoader(requireNotNull(context).contentResolver) }

    /** Giới hạn số ảnh nằm trong bộ nhớ cùng lúc, dù nhiều app cùng hỏi. */
    private val slots = Semaphore(4)

    private val callers = AtomicInteger()

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = if (trackId(uri) == null) null else JPEG

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val id = trackId(uri)
        if (mode != "r" || id == null) throw FileNotFoundException("No cover here")
        val isCar = (caller?.invoke() ?: callingPackage) == ANDROID_AUTO
        val cover = try {
            // Từ chối ngay, không xếp hàng: người chờ nào cũng giữ một luồng nhận lệnh của cả app.
            if (callers.incrementAndGet() > MAX_CALLERS) throw FileNotFoundException("Too many covers at once")
            runBlocking { withTimeoutOrNull(waitMs) { slots.withPermit { (if (isCar) lyricCover(uri) else null) ?: find(id)?.let { load(it) }?.let { cover -> toFile { cover.writeJpeg(it) } } } } }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            Log.w("ArtProvider", "Could not read a cover", e)
            null
        } finally {
            callers.decrementAndGet()
        }
        return cover ?: throw FileNotFoundException("No cover here")
    }

    private suspend fun lyricCover(uri: Uri): ParcelFileDescriptor? {
        if (realCover(uri) == uri) return null
        val jpeg = findLyricCover.let { if (it != null) it(uri) else app()?.lyricCovers?.find(uri) }
        return jpeg?.let { toFile { file -> file.write(it); true } }
    }

    private suspend fun app() = (context?.applicationContext as? MunMusicApp)?.ready?.await()

    private suspend fun find(id: Long): Track? {
        findTrack?.let { return it(id) }
        return app()?.library?.awaitLoaded()?.track(id)
    }

    private suspend fun load(track: Track): Bitmap? {
        readCover?.let { return it(track) }
        return covers.load(track.uri, MAX_ART_PX, track.fileVersion)
    }

    /**
     * File tạm được xóa ngay khi vừa mở: nơi nhận vẫn đọc được tới khi đóng, còn trên máy không để lại gì. Không dùng
     * pipe vì nơi nhận không chịu đọc sẽ giữ luồng ghi mãi.
     */
    private fun toFile(write: (OutputStream) -> Boolean): ParcelFileDescriptor {
        val file = File.createTempFile("cover", null, requireNotNull(context).cacheDir)
        try {
            file.outputStream().use { check(write(it)) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

/** Id bài khi [uri] đúng dạng `track/<id>` hoặc `track/<id>/<phiên bản>`, không thừa phần nào, có thể đứng sau `lyrics/<chữ>`. */
private fun trackId(uri: Uri): Long? {
    val path = realCover(uri).pathSegments
    if (uri.query != null || uri.fragment != null || path.size !in 2..3 || path[0] != "track") return null
    return path[1].toLongOrNull()
}

/** Android có thể trả ảnh lớn hơn cỡ đã xin. */
private fun Bitmap.fitted(): Bitmap {
    val largest = maxOf(width, height)
    if (largest <= MAX_ART_PX) return this
    fun side(px: Int) = (px.toLong() * MAX_ART_PX / largest).toInt().coerceAtLeast(1)
    return scale(side(width), side(height))
}

/** Ảnh bìa gửi ra ngoài app, tối đa [MAX_ART_PX]. */
internal fun Bitmap.writeJpeg(to: OutputStream): Boolean = fitted().compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, to)
