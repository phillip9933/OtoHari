package app.otohari.core

enum class SeekStyle(val title: String) {
    Standard("Standard"), Animated("Animated wave"), Waveform("Song waveform"),
    Fader("Fader"), Meter("Meter"), Glow("Glow"), Lcd("LCD");

    val key get() = name.lowercase()
}

/** Null means the shipping layout omitted the option. Keep omissions when sharing the grid. */
data class TimelineOptions(val seekStyle: SeekStyle? = null, val showElapsed: Boolean? = null,
                           val showDuration: Boolean? = null, val showRemaining: Boolean? = null) {
    val style get() = seekStyle ?: SeekStyle.Standard
    val elapsed get() = showElapsed ?: true
    val duration get() = showDuration ?: true
    val remaining get() = showRemaining ?: false

    val key get() = listOf(seekStyle?.key.orEmpty(), showElapsed, showDuration, showRemaining)
        .joinToString("/") { it?.toString().orEmpty() }

    fun stamp(position: Long, length: Long): String {
        fun clock(ms: Long) = if (ms < 0) "–:––" else "${ms / 60000}:" + (ms / 1000 % 60).toString().padStart(2, '0')
        val current = position.coerceAtLeast(0).let { if (length > 0) minOf(length, it) else it }
        return buildList {
            if (elapsed) add(clock(current))
            if (duration) add(clock(if (length > 0) length else -1))
            if (remaining) add(if (length > 0) "−" + clock(length - current) else "–:––")
        }.joinToString(" / ")
    }

    companion object {
        fun restore(text: String?): TimelineOptions {
            val parts = text?.split('/') ?: return TimelineOptions()
            if (parts.size != 4) return TimelineOptions()
            return TimelineOptions(SeekStyle.entries.find { it.key == parts[0] },
                parts[1].toBooleanStrictOrNull(), parts[2].toBooleanStrictOrNull(), parts[3].toBooleanStrictOrNull())
                .takeIf { it.key == text } ?: TimelineOptions()
        }
    }
}
