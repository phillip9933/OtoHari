package app.otohari.core

/** Match Apple. Keep the selected theme's inks and check contrast for each track row role. */
val Palette.printedPaper: Int
    get() {
        val isDark = dark
        val tint = if (isDark) text else canvas
        for (amount in (if (isDark) 8 else 12) downTo 1) {
            var paper = 0
            for (shift in 0..16 step 8) {
                val base = surface shr shift and 255
                val target = tint shr shift and 255
                val channel = (base * (100 - amount) + target * amount + 50) / 100
                paper = paper or (channel shl shift)
            }
            val candidate = copy(canvas = paper, surface = paper)
            if (candidate.dark == isDark && candidate.readable) return paper
        }
        return surface
    }
