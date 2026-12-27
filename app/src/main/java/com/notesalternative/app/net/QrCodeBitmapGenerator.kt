package com.notesalternative.app.net

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Generates crisp, 1-bit pure black & white QR code bitmaps (Bitmap.DENSITY_NONE)
 * optimized for instant phone camera scanning on 300 PPI monochrome E-Ink displays.
 */
object QrCodeBitmapGenerator {

    fun generate(content: String, sizePx: Int = 520): Bitmap {
        val clampedSize = sizePx.coerceIn(180, 1024)
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, clampedSize, clampedSize, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            density = Bitmap.DENSITY_NONE
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }
}
