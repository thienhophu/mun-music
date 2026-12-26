package com.munmusic.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MunColors {
    val Background = Color(0xFF0B0B0D)
    val Surface = Color(0xFF17171A)
    val TextPrimary = Color(0xFFF2F2F2)
    val TextSecondary = Color(0xFF9A9AA0)

    /** Chỉ dùng cho trạng thái đang chọn hoặc đang phát. */
    val Accent = Color(0xFFE8A23D)
}

// Accent cố ý không nằm trong bảng màu: Material dùng `primary` cho cả nút bấm thường.
// Nơi nào cần đánh dấu "đang chọn/đang phát" thì gọi thẳng MunColors.Accent.
private val colorScheme = darkColorScheme(
    primary = MunColors.TextPrimary,
    onPrimary = MunColors.Background,
    primaryContainer = MunColors.Surface,
    onPrimaryContainer = MunColors.TextPrimary,
    secondary = MunColors.TextSecondary,
    onSecondary = MunColors.Background,
    secondaryContainer = MunColors.Surface,
    onSecondaryContainer = MunColors.TextPrimary,
    tertiary = MunColors.TextSecondary,
    onTertiary = MunColors.Background,
    tertiaryContainer = MunColors.Surface,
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
    surfaceContainerHigh = MunColors.Surface,
    surfaceContainerHighest = MunColors.Surface,
    outline = MunColors.TextSecondary,
    outlineVariant = MunColors.Surface,
)

/** Giao diện chỉ có nền tối, không theo cài đặt sáng/tối của máy. */
@Composable
fun MunTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colorScheme, content = content)
}
