package app.otohari.playback

import app.otohari.core.ReplayGain
import app.otohari.core.SoundSettings

/** Never persist raw output addresses or display names. */
data class AudioOutput(val key: String, val name: String, val format: String = "", internal val earlierId: String? = null)

/** A device has one fallback EQ and optional calibrations. Music taste belongs to the listener.
 * ReplayGain is independent of both, so changing headphones never changes its mode. */
@ConsistentCopyVisibility
data class Equalization internal constructor(
    val defaults: SoundSettings = SoundSettings(),
    val output: AudioOutput? = null,
    internal val calibration: SoundSettings? = null,
    val music: String? = null
) {
    val assigned get() = calibration != null
    val curve get() = calibration?.copy(gain = defaults.gain) ?: defaults
    val effective: SoundSettings get() {
        val base = curve
        val preset = SoundSettings.presets[music] ?: return base
        if (!base.enabled) return base.copy(enabled = true, levels = preset)
        val combined = preset.zip(base.levels, Int::plus)
        val headroom = maxOf(0, combined.max())
        return base.copy(levels = combined.map { maxOf(-12, it - headroom) })
    }

    internal fun route(next: AudioOutput?, saved: SoundSettings?) =
        copy(output = next, calibration = if (next == null) null else saved)

    internal fun listener(preset: String?) = copy(music = preset?.takeIf { it in SoundSettings.presets })

    internal fun assign(expected: String, enable: Boolean): Equalization {
        if (expected != output?.key) return this
        return copy(calibration = if (enable) curve else null)
    }

    internal fun edit(expected: Equalization, settings: SoundSettings): Equalization {
        if (output?.key != expected.output?.key || assigned != expected.assigned) return this
        val next = settings.copy(gain = defaults.gain)
        return if (assigned) copy(calibration = next) else copy(defaults = next)
    }

    internal fun restore(curve: EarlierCurve): Equalization {
        val settings = curve.settings.copy(gain = defaults.gain)
        return when {
            curve.outputKey == null -> copy(defaults = settings)
            output?.key == curve.outputKey -> copy(calibration = settings)
            else -> this
        }
    }

    internal fun replay(mode: ReplayGain) = copy(defaults = defaults.copy(gain = mode))
}
