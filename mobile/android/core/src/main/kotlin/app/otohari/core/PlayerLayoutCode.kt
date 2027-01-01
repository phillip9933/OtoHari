package app.otohari.core

import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.io.encoding.Base64

/** Same offline QR payload as the shipping layout editor. Only accept complete, bounded streams. */
object PlayerLayoutCode {
    private const val prefix = "OTOHARI1:"
    private const val limit = 1200
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun encode(grid: PlayerGrid): String? {
        val compressor = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        return try {
            compressor.setInput(grid.encode().encodeToByteArray())
            compressor.finish()
            val bytes = ByteArray(900)
            val count = compressor.deflate(bytes)
            if (!compressor.finished()) return null
            (prefix + codec.encode(bytes, 0, count)).takeIf { it.length <= limit }
        } finally {
            compressor.end()
        }
    }

    fun read(text: String): PlayerGrid? {
        if (text.length > 65536) return null
        val value = text.trim()
        if (!value.startsWith(prefix)) return PlayerGrid.importLayout(text)
        if (value.length > limit) return null
        return runCatching {
            val bytes = codec.decode(value.substring(prefix.length))
            val inflater = Inflater(true)
            try {
                inflater.setInput(bytes)
                val decoded = ByteArray(65537)
                val count = inflater.inflate(decoded)
                require(count in 1..65536 && inflater.finished() && inflater.remaining == 0)
                PlayerGrid.importLayout(decoded.decodeToString(0, count, throwOnInvalidSequence = true))
            } finally {
                inflater.end()
            }
        }.getOrNull()
    }
}
