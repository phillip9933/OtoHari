package app.otohari.core

import kotlin.math.PI
import kotlin.math.roundToInt

/** A bounded subset of DN's CSS. Only opaque sRGB literals become device colors. */
internal object ProfileColor {
    private val decimal = Regex("""[+-]?(?:[0-9]*\.)?[0-9]+""")
    private val whitespace = Regex("""[ \t\r\n\u000c]+""")
    private val opaque = Regex("""\+?0*(?:1(?:\.0+)?|100(?:\.0+)?%)""")

    fun parse(input: String): Int? {
        if (input.isEmpty() || input.length > 128 ||
            input.any { it !in ' '..'~' && it !in "\t\n\r\u000c" }) return null
        val text = input.lowercase()
        if (text.startsWith('#')) {
            val digits = text.drop(1)
            if (digits.any { it !in "0123456789abcdef" }) return null
            return when (digits.length) {
                3, 4 -> {
                    if (digits.length == 4 && digits.last() != 'f') return null
                    digits.take(3).map { "$it$it" }.joinToString("").toInt(16)
                }
                6, 8 -> if (digits.length == 6 || digits.endsWith("ff")) digits.take(6).toInt(16) else null
                else -> null
            }
        }
        val model = text.substringBefore('(')
        if (model !in listOf("rgb", "rgba", "hsl", "hsla") || !text.endsWith(')')) return null
        val body = text.substringAfter('(').dropLast(1)
        val commas = ',' in body
        val parts = if (commas) {
            val items = body.split(',').map { it.trim() }
            if (items.size !in 3..4 || (items.size == 4 && !opaque.matches(items[3]))) return null
            items.take(3)
        } else {
            val items = body.split('/')
            if (items.size > 2 || items.size == 2 && !opaque.matches(items[1].trim())) return null
            items[0].trim().split(whitespace)
        }
        if (parts.size != 3) return null

        fun channel(fraction: Double) = (fraction.coerceIn(0.0, 1.0) * 255).roundToInt()
        if (model.startsWith("rgb")) {
            // Comma syntax uses one unit for all three channels.
            if (commas && parts.any { it.endsWith('%') != parts.first().endsWith('%') }) return null
            var color = 0
            for (part in parts) {
                val fraction = if (part.endsWith('%')) percent(part) else
                    number(part)?.takeIf { it in 0.0..255.0 }?.div(255)
                color = (color shl 8) or channel(fraction ?: return null)
            }
            return color
        }
        val angle = parts[0]
        val unit = listOf("turn", "grad", "deg", "rad").firstOrNull { angle.endsWith(it) } ?: ""
        val turn = when (unit) { "turn" -> 1.0; "grad" -> 400.0; "rad" -> 2 * PI; else -> 360.0 }
        val hue = (number(angle.removeSuffix(unit)) ?: return null) % turn / turn * 12
        val saturation = percent(parts[1]) ?: return null
        val lightness = percent(parts[2]) ?: return null
        val chroma = saturation * minOf(lightness, 1 - lightness)
        fun component(offset: Int): Int {
            val k = (hue + 12 + offset) % 12
            return channel(lightness - chroma * minOf(k - 3, 9 - k).coerceIn(-1.0, 1.0))
        }
        return (component(0) shl 16) or (component(8) shl 8) or component(4)
    }

    private fun number(text: String) = text.takeIf(decimal::matches)?.toDoubleOrNull()
    private fun percent(text: String) = if (text.endsWith('%'))
        number(text.dropLast(1))?.takeIf { it in 0.0..100.0 }?.div(100) else null
}
