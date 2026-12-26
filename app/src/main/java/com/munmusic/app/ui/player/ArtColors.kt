package com.munmusic.app.ui.player

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import coil3.toBitmap
import com.munmusic.app.library.Track
import com.munmusic.app.ui.coverRequest
import com.munmusic.app.ui.theme.MunColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MIN_CONTRAST = 4.5
private const val SAMPLE_PX = 128

/** Màu nền từ màu ảnh bìa: giữ sắc màu, giảm độ sáng tới khi cả chữ chính lẫn chữ phụ đọc được. */
fun backgroundFrom(argb: Int): Int {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    var color = ColorUtils.HSLToColor(hsl)
    // Chữ phụ tối hơn chữ chính, nên đạt với chữ phụ là đạt cả hai.
    while (hsl[2] > 0f && ColorUtils.calculateContrast(MunColors.TextSecondary.toArgb(), color) < MIN_CONTRAST) {
        hsl[2] = (hsl[2] - 0.01f).coerceAtLeast(0f)
        color = ColorUtils.HSLToColor(hsl)
    }
    return color
}

/** Màu nền cho [track], chuyển dần khi đổi bài. Bài không có ảnh bìa thì dùng nền thường. */
@Composable
fun artBackground(track: Track): Color {
    val context = LocalContext.current
    var color by remember { mutableStateOf(MunColors.Background) }
    LaunchedEffect(track.uri, track.fileVersion) {
        color = coverColor(context, track)?.let { Color(backgroundFrom(it)) } ?: MunColors.Background
    }
    val animated by animateColorAsState(color, tween(600), label = "artBackground")
    return animated
}

private suspend fun coverColor(context: Context, track: Track): Int? {
    val request = coverRequest(context, track).size(SAMPLE_PX).build()
    val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: return null
    return withContext(Dispatchers.Default) {
        val bitmap = image.toBitmap()
        val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }
        val palette = Palette.from(readable).generate()
        (palette.vibrantSwatch ?: palette.dominantSwatch)?.rgb
    }
}
