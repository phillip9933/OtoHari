package app.otohari.core

import kotlin.math.roundToInt

enum class ArtworkScope(val key: String) {
    Off("off"),
    Player("player"),
    App("app"),
    Frosted("frosted"),
    FrostedApp("frosted-app");

    val label get() = label(AppLanguage.en)
    fun label(language: AppLanguage) = language[when (this) {
        Off -> InterfaceLabel.ArtDisabled
        Player -> InterfaceLabel.ArtPlayer
        App -> InterfaceLabel.ArtApp
        Frosted -> InterfaceLabel.ArtFrosted
        FrostedApp -> InterfaceLabel.ArtFrostedApp
    }]

    val glass get() = this == Frosted || this == FrostedApp
    fun active(player: Boolean, queue: Boolean) = when (this) {
        Off -> false
        Player -> player || queue
        Frosted -> player
        App, FrostedApp -> true
    }

    companion object {
        fun restore(key: String?) = entries.firstOrNull { it.key == key } ?: Off
    }
}

/** One bounded, straight-alpha sRGB sample. The glass backdrop is an opaque, low-frequency 8 × 8 image. */
class ArtworkTheme private constructor(val colors: Palette, val glass: Palette, val backdrop: IntArray) {
    private class Bucket {
        var weight = 0.0
        private val sums = DoubleArray(3)
        fun add(color: Int, amount: Double) {
            weight += amount
            for (i in 0..2) sums[i] += channel(color, i) * amount
        }
        fun mean() = rgb { (sums[it] / weight).roundToInt() }
    }

    companion object {
        const val SAMPLE = 32
        const val SIDE = 8
        private const val WHITE = 0xffffff
        private const val GLASS = 0x16151b
        private fun channel(c: Int, i: Int) = c ushr (i * 8) and 255
        private inline fun rgb(part: (Int) -> Int) = part(0) or (part(1) shl 8) or (part(2) shl 16)
        private fun mix(a: Int, b: Int, amount: Double) = rgb {
            (channel(a, it) + (channel(b, it) - channel(a, it)) * amount).roundToInt()
        }

        private fun readable(color: Int, surface: Int, ink: Int, ratio: Double): Int {
            val base = light(surface) + .05
            for (step in 0..15) {
                val candidate = mix(color, ink, step / 16.0)
                val value = light(candidate) + .05
                if (if (ink == 0) base >= value * ratio else value >= base * ratio) return candidate
            }
            return ink
        }

        fun sample(pixels: IntArray): ArtworkTheme? {
            if (pixels.size != SAMPLE * SAMPLE) return null
            val families = linkedMapOf<Int, Bucket>()
            val blocks = Array(SIDE * SIDE) { Bucket() }
            for ((i, color) in pixels.withIndex()) {
                val alpha = (color ushr 24) / 255.0
                val block = (i / SAMPLE / 4) * SIDE + (i % SAMPLE / 4)
                blocks[block].add(mix(GLASS, color, alpha), 1.0)
                if (alpha < .5) continue
                val r = channel(color, 2)
                val g = channel(color, 1)
                val b = channel(color, 0)
                val weight = alpha * (1 + (maxOf(r, g, b) - minOf(r, g, b)) / 255.0)
                families.getOrPut(color and 0xe0e0e0) { Bucket() }.add(color, weight)
            }
            val ranked = families.values.sortedByDescending { it.weight }
            val top = ranked.firstOrNull() ?: return null
            val main = top.mean()
            val alternate = ranked.drop(1).takeWhile { it.weight >= top.weight * .15 }.firstOrNull { bucket ->
                val other = bucket.mean()
                (0..2).sumOf { val d = channel(main, it) - channel(other, it); d * d } >= 4900
            }?.mean() ?: main
            val ink = if (light(main) > .17913) 0 else WHITE
            val canvas = mix(main, WHITE - ink, .25)
            val raised = mix(canvas, ink, .1)
            val colors = Palette(canvas, mix(canvas, ink, .05), readable(mix(main, ink, .88), raised, ink, 7.0),
                readable(main, raised, ink, 4.5), readable(alternate, raised, ink, 4.5))
            // Bound even a white cover. Controls and text must remain legible anywhere on the blur.
            val glass = Palette(GLASS, 0x242329, WHITE, 0xece8ef, readable(alternate, 0x515151, WHITE, 4.5))
            val backdrop = IntArray(blocks.size) { index ->
                val sum = Bucket()
                for (dy in -1..1) for (dx in -1..1) {
                    val x = (index % SIDE + dx).coerceIn(0, SIDE - 1)
                    val y = (index / SIDE + dy).coerceIn(0, SIDE - 1)
                    sum.add(blocks[y * SIDE + x].mean(), (if (dx == 0) 2.0 else 1.0) * (if (dy == 0) 2.0 else 1.0))
                }
                mix(0x06060a, sum.mean(), .29) or 0xff000000.toInt()
            }
            return ArtworkTheme(colors, glass, backdrop)
        }
    }
}

/** Stored on the artwork tile. Only an expanded layout can override the device background. */
enum class PlayerFinish(val key: String, val title: String, val palette: Palette? = null) {
    Theme("theme", "Theme"),
    Frosted("frosted", "Frosted glass"),
    Graphite("graphite", "Graphite", Palette(0x292f33, 0x383e42, 0xf3f4f5, 0xd0d8db, 0xe3eef1)),
    Silver("silver", "Brushed silver", Palette(0xb2bcbc, 0xd5d9d6, 0x141d23, 0x273740, 0x1d313b)),
    Walnut("walnut", "Walnut", Palette(0x412a1f, 0x513728, 0xfff1e0, 0xead3ba, 0xffdcaa));

    fun scope(base: ArtworkScope) = when (this) {
        Theme -> base
        Frosted -> ArtworkScope.Frosted
        else -> ArtworkScope.Off
    }
}
