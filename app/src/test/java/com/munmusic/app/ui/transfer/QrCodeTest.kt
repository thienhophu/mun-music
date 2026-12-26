package com.munmusic.app.ui.transfer

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QrCodeTest {
    private val url = "http://192.168.100.200:8089"

    @Test fun readsBackAsTheAddress() {
        val code = qrCode(url)
        val scale = 8
        val side = code.width * scale
        val pixels = IntArray(side * side) { i ->
            if (code[i % side / scale, i / side / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(url, QRCodeReader().decode(image).text)
    }

    @Test fun hasAQuietZoneOfFourModules() {
        val code = qrCode(url)
        for (edge in 0..3) for (i in 0 until code.width) {
            assertFalse(code[i, edge] || code[edge, i] || code[i, code.width - 1 - edge] || code[code.width - 1 - edge, i])
        }
    }
}
