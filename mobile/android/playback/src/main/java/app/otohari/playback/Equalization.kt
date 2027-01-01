package app.otohari.playback

import app.otohari.core.ReplayGain
import app.otohari.core.SoundSettings

/** Never persist raw output addresses or display names. */
data class AudioOutput(val key: String, val name: String, val format: String = "")

/** A device has one fallback EQ and optional calibrations. Music taste belongs to the listener.
 * ReplayGain is independent of both, so changing headphones never changes its mode. */
@ConsistentCopyVisibility
data class Equalization internal constructor(
    val defaults: SoundSettings = SoundSettings(),
    val output: AudioOutput? = null,
    internal val calibration: SoundSettings? = null,
    val music: String? = null,
    val headphone: app.otohari.core.HeadphoneEQ? = null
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

    internal fun route(next: AudioOutput?, saved: SoundSettings?, correction: app.otohari.core.HeadphoneEQ? = null) =
        copy(output = next, calibration = if (next == null) null else saved, headphone = correction.takeIf { next != null })

    internal fun correct(expected: AudioOutput, correction: app.otohari.core.HeadphoneEQ?) =
        if (expected.key == output?.key) copy(headphone = correction) else this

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

    internal fun replay(mode: ReplayGain) = copy(defaults = defaults.copy(gain = mode))
}
