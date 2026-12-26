package com.munmusic.app.ui.transfer

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Mã QR của [text], mỗi ô vuông là một phần tử, kèm viền trắng 4 ô theo chuẩn để máy ảnh nào cũng tìm ra mã. */
internal fun qrCode(text: String): BitMatrix = QRCodeWriter().encode(
    text,
    BarcodeFormat.QR_CODE,
    0,
    0,
    mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
)

/** Luôn vẽ đen trên trắng dù app nền tối: nhiều máy ảnh không đọc được mã đảo màu. */
@Composable
internal fun QrCode(text: String, description: String, modifier: Modifier = Modifier) {
    val code = remember(text) { qrCode(text) }
    Canvas(
        modifier.semantics {
            contentDescription = description
            role = Role.Image
        },
    ) {
        drawRect(Color.White)
        // Cạnh ô là số pixel nguyên, để các ô đều nhau và không có đường mờ ở giữa.
        val cell = (size.minDimension / code.width).toInt().coerceAtLeast(1).toFloat()
        val left = ((size.width - cell * code.width) / 2).toInt()
        val top = ((size.height - cell * code.width) / 2).toInt()
        for (y in 0 until code.height) for (x in 0 until code.width) {
            if (code[x, y]) drawRect(Color.Black, Offset(left + x * cell, top + y * cell), Size(cell, cell))
        }
    }
}
