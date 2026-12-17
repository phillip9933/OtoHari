package app.otohari.playback

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class DecoderRecoveryTest {
    @Test fun preferExtractorOverAnAmbiguousOrMissingPlaylistFormat() {
        assertEquals(DecoderRecovery.FLAC, DecoderRecovery.target(MimeTypes.AUDIO_ALAC, "mp3"))
        assertEquals(DecoderRecovery.Opus, DecoderRecovery.target(MimeTypes.AUDIO_MPEG, null))
        assertEquals(DecoderRecovery.MP3, DecoderRecovery.target(MimeTypes.AUDIO_FLAC, "m4a"))
    }

    @Test fun keepTheLosslessFallbackForUnidentifiedAndPossibleAlacSources() {
        for (label in listOf(null, "", "  M4A ", "ALAC", "wav")) {
            assertEquals(DecoderRecovery.FLAC, DecoderRecovery.target(null, label))
        }
        assertEquals(DecoderRecovery.Opus, DecoderRecovery.target(null, " MP3 "))
        assertEquals(DecoderRecovery.MP3, DecoderRecovery.target(null, "flac"))
    }
}
