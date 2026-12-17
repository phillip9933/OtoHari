package app.otohari.playback

import androidx.media3.common.Format
import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test

class EqualizationTest {
    private val manual = SavedTrack(Track("1", "Test", "", "", ""), java.io.File("fixture"), 42)
    private val headphones = AudioOutput("a", "Headphones")
    private val receiver = AudioOutput("b", "Headphones")
    private val rock = SoundSettings(ReplayGain.Track, true, SoundSettings.presets.getValue("Rock"))
    private val boost = SoundSettings(ReplayGain.Off, true, SoundSettings.presets.getValue("Bass Boost"))

    @Test fun outputEditsSurviveReconnectionWithoutChangingDefaultsOrNormalization() {
        val selected = Equalization(rock).route(headphones, null).assign("a", true)
        assertEquals(rock, selected.curve)
        val personal = selected.edit(selected, boost)
        val swapped = personal.route(receiver, null).replay(ReplayGain.Album)
        assertEquals(rock.levels, swapped.effective.active)
        assertEquals(swapped, swapped.assign("a", true))
        assertEquals(swapped, swapped.edit(selected, boost))
        val back = swapped.route(headphones, personal.calibration)
        assertEquals(boost.levels, back.effective.active)
        assertEquals(ReplayGain.Album, back.effective.gain)
        val reset = back.assign("a", false)
        assertEquals(rock.levels, reset.effective.active)
        assertEquals(reset, reset.edit(back, boost))
    }

    @Test fun musicProfileCombinesWithoutClippingOrPersistingTheMix() {
        val both = Equalization(rock).listener("Bass Boost")
        assertEquals(listOf(0, -3, -6, -10, -12, -12, -10, -9, -8, -8), both.effective.active)
        assertEquals(rock, both.listener(null).effective)
        assertEquals(rock, both.listener("unknown").effective)
        assertEquals(boost.levels, Equalization().listener("Bass Boost").effective.active)
        val actual = SoundFrame(both.effective, emptyMap(), null, Loudness(), 1).resolve(null, Loudness())
        assertEquals(both.effective.active, actual.levels)
    }

    @Test fun signalDistinguishesRefusedConversionFromCompatibleDirectStream() {
        val quality = StreamQuality(Codec.MP3, 320)
        val fallback = StreamDelivery.opened(quality, true, converted = false, declined = true, direct = true)
        assertEquals("Wi-Fi", fallback.profile)
        assertEquals("MP3 · 320 kbps", fallback.requested)
        assertEquals("Original after conversion declined", fallback.response)
        assertEquals("Original file", StreamDelivery.opened(quality, false, false, false, true).response)
        assertEquals("Live conversion", StreamDelivery.opened(quality, false, true, false, false).response)
        val unknown = StreamDelivery.opened(quality, null, false, false, false)
        assertNull(unknown.response)
        assertTrue(unknown.profile.contains("unknown"))
        val format = Format.Builder().build()
        assertEquals("DN stream", StreamInfo.from(format, null, false, unknown).source)
        assertNull(StreamInfo.from(format, manual, false, fallback).delivery)
    }

    @Test fun signalReflectsDecoderAndOpenedSource() {
        val track = Format.Builder().setSampleMimeType("audio/mpeg").setChannelCount(2)
            .setSampleRate(44100).setAverageBitrate(192000).build()
        assertEquals(StreamInfo("Converted stream", "MP3 · 44100 Hz · Stereo · 192 kbps"),
            StreamInfo.from(track, null, true))
        assertEquals("Manual download", StreamInfo.from(track, manual, false).source)
        assertEquals("Automatic download", StreamInfo.from(track, manual.copy(automatic = true), false).source)
        assertEquals("Playback cache", StreamInfo.from(track, manual.copy(cached = true), false).source)
        assertEquals(StreamInfo("Original stream", ""), StreamInfo.from(Format.Builder().build(), null, false))
    }
}
