package app.otohari.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException

/** One alternate DN representation for an undecodable original. Never a saved quality setting. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal enum class DecoderRecovery(val label: String) {
    FLAC("FLAC"), MP3("MP3 · 192 kbps"), Opus("Opus · 192 kbps");

    fun request(original: Uri): Uri {
        val url = original.buildUpon().clearQuery().appendQueryParameter("format", name.lowercase())
        if (this != FLAC) url.appendQueryParameter("max_bitrate", "192")
        return url.build()
    }

    companion object {
        // Media3 can report READY while its clock advances with no audible track.
        fun missingAudio(player: Player): Boolean = player.playbackState == Player.STATE_READY &&
            !player.currentTracks.isEmpty && !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)

        fun needed(player: Player): Boolean {
            if (!player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE)
                return false
            return when (player.playerError?.errorCode) {
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
                null -> missingAudio(player)
                else -> false
            }
        }

        fun choose(player: Player, entry: AudioEntry): DecoderRecovery {
            val mime = (player.playerError as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
            return target(mime ?: entry.sourceMime, entry.track.format)
        }

        fun target(mime: String?, format: String?): DecoderRecovery = when (mime) {
            MimeTypes.AUDIO_ALAC -> FLAC
            MimeTypes.AUDIO_MPEG -> Opus
            MimeTypes.AUDIO_FLAC -> MP3
            else -> when (format.orEmpty().trim().lowercase()) {
                "alac", "m4a", "wav", "" -> FLAC
                "mp3" -> Opus
                else -> MP3
            }
        }
    }
}
