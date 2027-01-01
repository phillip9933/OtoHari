package app.otohari.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import app.otohari.core.audioDescription
import app.otohari.core.SavedTrack
import app.otohari.core.SignalFidelity
import app.otohari.core.SoundSettings
import app.otohari.core.Codec
import app.otohari.core.StreamQuality

/** Snapshot at stream open. A changed preference or route must not relabel audio already playing. */
data class StreamDelivery(val profile: String, val requested: String, val response: String?) {
    companion object {
        internal fun opened(quality: StreamQuality, wifi: Boolean?, converted: Boolean,
                            declined: Boolean, direct: Boolean): StreamDelivery {
            val profile = when (wifi) {
                true -> "Wi-Fi"
                false -> "Mobile data"
                null -> "Mobile data (connection unknown)"
            }
            val requested = if (quality.codec == Codec.Original) "Original" else quality.codec.name + " · " + quality.kbps + " kbps"
            val response = when {
                declined -> "Original after conversion declined"
                converted -> "Live conversion"
                direct || quality.codec == Codec.Original -> "Original file"
                else -> null
            }
            return StreamDelivery(profile, requested, response)
        }
    }
}

// A later promotion changes the offline copy, not the source that supplied these bytes.
val SavedTrack.playbackSource: String
    get() = when {
        cached -> "Playback cache"
        automatic -> "Automatic download"
        else -> "Manual download"
    }

data class StreamInfo(
    val source: String, val format: String, val delivery: StreamDelivery? = null,
    val fidelity: SignalFidelity = SignalFidelity.Unknown,
    val sampleRate: Int = 0, val channels: Int = 0
) {
    // The saved file and the decoder may have different rates. Never report a
    // filter as active on an unknown feed or a format the engine bypasses.
    fun signalSettings(configured: SoundSettings): SoundSettings {
        // FilterBank skips individual zero-gain and out-of-band graphic filters.
        // Parametric filters, in contrast, are accepted or bypassed together.
        val graphic = configured.enabled && channels > 0 && configured.levels.indices.any {
            configured.levels[it] != 0 && 2 * SoundSettings.bands[it] < sampleRate
        }
        val profile = configured.parametric?.takeIf {
            channels in 1..8 && it.plan(sampleRate, enabled = true).bypass == null
        }
        return configured.copy(enabled = graphic, parametric = profile)
    }

    val local get() = source == "Playback cache" || source == "Automatic download" || source == "Manual download"
    val converted get() = source == "Converted stream" || delivery?.response == "Live conversion"
    val original get() = source == "Original stream"

    companion object {
        @JvmStatic
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun from(format: Format, saved: SavedTrack?, converted: Boolean, delivery: StreamDelivery? = null): StreamInfo {
            val source = when {
                saved != null -> saved.playbackSource
                converted -> "Converted stream"
                delivery != null && delivery.response == null -> "DN stream"
                else -> "Original stream"
            }
            val codec = when (format.sampleMimeType) {
                "audio/flac" -> "FLAC"
                "audio/mpeg" -> "MP3"
                "audio/mp4a-latm", "audio/aac" -> "AAC"
                "audio/opus" -> "Opus"
                "audio/vorbis" -> "Vorbis"
                "audio/alac" -> "ALAC"
                "audio/raw" -> "PCM"
                else -> null
            }
            val depth = when (format.pcmEncoding) {
                C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
                C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
                C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
                else -> 0
            }
            return StreamInfo(source, audioDescription(codec, format.sampleRate, format.channelCount,
                depth, format.averageBitrate / 1000), if (saved != null) null else delivery,
                SignalFidelity.from(codec, format.sampleRate, depth),
                format.sampleRate.coerceAtLeast(0), format.channelCount.coerceAtLeast(0))
        }
    }
}
