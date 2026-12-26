package com.munmusic.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MunColors {
    val Background = Color(0xFF0B0B0D)
    val Surface = Color(0xFF17171A)

    /** Nền của phần nổi trên Surface; phải khác Surface thì mới nhìn thấy. */
    val Raised = Color(0xFF2C2C32)

    /** Vạch chia mảnh; sáng hơn Raised vì chỉ dày 1 dp. */
    val Divider = Color(0xFF45454D)

    /** Phần chưa phát của thanh tua. */
    val SeekTrack = Color(0xFF75757E)

    val TextPrimary = Color(0xFFF2F2F2)
    val TextSecondary = Color(0xFF9A9AA0)

    /** Chỉ dùng cho trạng thái đang chọn hoặc đang phát. */
    val Accent = Color(0xFFE8A23D)
}

// Accent cố ý không nằm trong bảng màu: Material dùng `primary` cho cả nút bấm thường.
// Nơi nào cần đánh dấu "đang chọn/đang phát" thì gọi thẳng MunColors.Accent.
internal val munColorScheme = darkColorScheme(
    primary = MunColors.TextPrimary,
    onPrimary = MunColors.Background,
    primaryContainer = MunColors.Raised,
    onPrimaryContainer = MunColors.TextPrimary,
    secondary = MunColors.TextSecondary,
    onSecondary = MunColors.Background,
    secondaryContainer = MunColors.Raised,
    onSecondaryContainer = MunColors.TextPrimary,
    tertiary = MunColors.TextSecondary,
    onTertiary = MunColors.Background,
    tertiaryContainer = MunColors.Raised,
    onTertiaryContainer = MunColors.TextPrimary,
    background = MunColors.Background,
    onBackground = MunColors.TextPrimary,
    surface = MunColors.Background,
    onSurface = MunColors.TextPrimary,
    surfaceVariant = MunColors.Surface,
    onSurfaceVariant = MunColors.TextSecondary,
    surfaceTint = MunColors.Surface,
    surfaceContainerLowest = MunColors.Background,
    surfaceContainerLow = MunColors.Surface,
    surfaceContainer = MunColors.Surface,
    surfaceContainerHigh = MunColors.Raised,
    surfaceContainerHighest = MunColors.Raised,
    outline = MunColors.TextSecondary,
    outlineVariant = MunColors.Divider,
    // Snackbar: nền sáng, chữ và nút đều tối.
    inverseSurface = MunColors.TextPrimary,
    inverseOnSurface = MunColors.Background,
    inversePrimary = MunColors.Background,
    primaryFixed = MunColors.TextPrimary,
    primaryFixedDim = MunColors.TextSecondary,
    onPrimaryFixed = MunColors.Background,
    onPrimaryFixedVariant = MunColors.Raised,
    secondaryFixed = MunColors.TextPrimary,
    secondaryFixedDim = MunColors.TextSecondary,
    onSecondaryFixed = MunColors.Background,
    onSecondaryFixedVariant = MunColors.Raised,
    tertiaryFixed = MunColors.TextPrimary,
    tertiaryFixedDim = MunColors.TextSecondary,
    onTertiaryFixed = MunColors.Background,
    onTertiaryFixedVariant = MunColors.Raised,
)

/** Giao diện chỉ có nền tối, không theo cài đặt sáng/tối của máy. */
@Composable
fun MunTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = munColorScheme, content = content)
}
