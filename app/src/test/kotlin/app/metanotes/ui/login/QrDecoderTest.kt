package app.metanotes.ui.login

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Our glue around zxing: camera frames (brightness bytes with row padding) and pictures (pixels) in, text out. */
class QrDecoderTest {
    private val text = "nc://login/user:alex&password:Ab12-cd34-EF56-gh78-IJ90&server:https://10.0.2.2:8443"

    /** The code drawn at [scale] pixels per square, at an offset, on a page of [size] pixels. */
    private fun page(size: Int, scale: Int, dark: Int, light: Int): IntArray {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
        val px = IntArray(size * size) { light }
        val off = 37
        for (y in 0 until m.height * scale) for (x in 0 until m.width * scale) {
            if (m[x / scale, y / scale]) px[(off + y) * size + off + x] = dark
        }
        return px
    }

    @Test fun readsAPicture() {
        assertEquals(text, QrDecoder.fromPixels(page(600, 6, 0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 600, 600))
    }

    @Test fun readsALightOnDarkPicture() {
        // A screenshot from a dark theme can show the code light on dark.
        assertEquals(text, QrDecoder.fromPixels(page(600, 6, 0xFFFFFFFF.toInt(), 0xFF121214.toInt()), 600, 600))
    }

    @Test fun readsACameraFrameWithRowPadding() {
        val w = 480
        val h = 480
        val stride = 512 // camera rows often carry padding past the picture's width
        val px = page(w, 5, 0xFF202020.toInt(), 0xFFE0E0E0.toInt())
        val y = ByteArray(stride * h)
        for (r in 0 until h) for (c in 0 until w) y[r * stride + c] = (px[r * w + c] and 0xFF).toByte()
        assertEquals(text, QrDecoder.fromLuminance(y, stride, w, h))
    }

    @Test fun nothingInAnEmptyPicture() {
        assertNull(QrDecoder.fromPixels(IntArray(200 * 200) { 0xFFFFFFFF.toInt() }, 200, 200))
    }
}
