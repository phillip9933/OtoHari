package app.otohari.listening

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal object LayoutBarcode {
    const val size = 1080

    fun render(code: String): IntArray {
        val bits = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, size, size,
            buildMap {
                put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H)
                put(EncodeHintType.MARGIN, 4)
                if (code.any { it.code > 127 }) put(EncodeHintType.CHARACTER_SET, "UTF-8")
            })
        return IntArray(bits.width * bits.height) {
            if (bits[it % bits.width, it / bits.width]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
    }

    fun read(width: Int, height: Int, pixels: IntArray, prefix: String = "OTOHARI1:") =
        decode(width, height, pixels).also { require(it.startsWith(prefix)) }

    fun decode(width: Int, height: Int, pixels: IntArray): String {
        val source = RGBLuminanceSource(width, height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        val result = try {
            QRCodeReader().decode(binary, mapOf(DecodeHintType.TRY_HARDER to true))
        } catch (_: ReaderException) {
            // Dense exported images can fool the finder even with a perfect white border.
            QRCodeReader().decode(binary, mapOf(DecodeHintType.PURE_BARCODE to true))
        }
        return result.text
    }
}
