package com.munmusic.app.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.pxOrElse
import com.munmusic.app.R
import com.munmusic.app.library.Track
import com.munmusic.app.ui.theme.MunColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException

/** Cạnh lớn nhất của ảnh bìa được giải mã, đủ nét cho ảnh gần hết chiều ngang màn hình. */
const val MAX_COVER_PX = 1024

/** Ảnh bìa của [track], hoặc nốt nhạc khi chưa có bài hay file không kèm ảnh. */
@Composable
fun AlbumArt(track: Track?, modifier: Modifier = Modifier) {
    Box(modifier.background(MunColors.Surface), contentAlignment = Alignment.Center) {
        Icon(
            painter = painterResource(R.drawable.ic_note),
            contentDescription = null,
            tint = MunColors.TextSecondary,
            modifier = Modifier.fillMaxSize(0.4f),
        )
        if (track != null) {
            val context = LocalContext.current
            val request = remember(track.uri, track.fileVersion) {
                coverRequest(context, track).crossfade(true).build()
            }
            // Tên bài, tên album luôn nằm cạnh ảnh nên trình đọc màn hình không cần đọc ảnh.
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Yêu cầu tải ảnh bìa của [track] qua ImageLoader chung. */
fun coverRequest(context: Context, track: Track): ImageRequest.Builder =
    ImageRequest.Builder(context).data(Cover(track.uri, track.fileVersion)).precision(Precision.INEXACT)

/** ImageLoader chung của app, biết cách đọc [Cover] qua MediaStore. */
fun coverImageLoader(context: Context): ImageLoader {
    val covers = CoverLoader(context.contentResolver)
    return ImageLoader.Builder(context)
        .components {
            add(Keyer<Cover> { cover, _ -> "${cover.uri}#${cover.fileVersion}" })
            add(Fetcher.Factory<Cover> { cover, options, _ -> CoverFetcher(cover, options, covers) })
        }
        .build()
}

/** Khóa theo từng file, không theo album: MediaStore gộp các file thiếu thẻ vào chung một album. */
private data class Cover(val uri: String, val fileVersion: String)

private class CoverFetcher(
    private val cover: Cover,
    private val options: Options,
    private val covers: CoverLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val size = maxOf(
            options.size.width.pxOrElse { MAX_COVER_PX },
            options.size.height.pxOrElse { MAX_COVER_PX },
        ).coerceAtMost(MAX_COVER_PX)
        val bitmap = covers.load(cover.uri, size, cover.fileVersion) ?: throw IOException("No cover art in file")
        return ImageFetchResult(
            image = bitmap.asImage(),
            // Ảnh nhỏ hơn yêu cầu nghĩa là file không có bản lớn hơn, khỏi đọc lại khi cần cỡ to.
            isSampled = maxOf(bitmap.width, bitmap.height) >= size && size < MAX_COVER_PX,
            dataSource = DataSource.DISK,
        )
    }
}

/** Đọc ảnh bìa ở luồng nền và nhớ file nào không có ảnh, để cuộn lại không phải mở file lần nữa. */
class CoverLoader(private val read: (uri: String, size: Int, signal: CancellationSignal) -> Bitmap) {
    constructor(resolver: ContentResolver) : this(
        { uri, size, signal -> resolver.loadThumbnail(Uri.parse(uri), Size(size, size), signal) },
    )

    /** Ít luồng thôi: vuốt nhanh qua cả nghìn bài không được làm nghẽn MediaStore. */
    private val dispatcher = Dispatchers.IO.limitedParallelism(4)
    private val withoutCover = LruCache<String, Unit>(5000)

    suspend fun load(uri: String, size: Int, fileVersion: String = ""): Bitmap? {
        // File được thay bằng file khác thì phải đọc lại.
        val file = "$uri#$fileVersion"
        if (withoutCover[file] != null) return null
        return withContext(dispatcher) {
            suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                val bitmap = runCatching { read(uri, size.coerceIn(1, MAX_COVER_PX), signal) }
                if (bitmap.exceptionOrNull() is IOException && !signal.isCanceled) withoutCover.put(file, Unit)
                continuation.resumeWith(Result.success(bitmap.getOrNull()))
            }
        }
    }
}
