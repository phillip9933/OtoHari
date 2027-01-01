package app.otohari.playback

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import app.otohari.core.CrossfeedMode
import app.otohari.core.Loudness
import app.otohari.core.ReplayGain
import app.otohari.core.SoundSettings
import app.otohari.core.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioDspTest {
    private class StubSink(
        private val proxy: AudioSink = stubProxy()
    ) : AudioSink by proxy {
        val written = ByteArrayOutputStream()
        var lastFormat: Format? = null
        var support = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        var rejectEncoding: Int? = null
        var rejectStart = false
        var probes = 0

        override fun getFormatSupport(format: Format): Int = support

        override fun configure(format: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            if (rejectEncoding == format.pcmEncoding) throw AudioSink.ConfigurationException("rejected", format)
            lastFormat = format
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (rejectStart) {
                rejectStart = false
                throw AudioSink.InitializationException("rejected", 0, checkNotNull(lastFormat), false, null)
            }
            val copy = ByteArray(buffer.remaining())
            buffer.get(copy)
            written.write(copy)
            return true
        }

        fun floats(): FloatArray {
            val bytes = written.toByteArray()
            val out = FloatArray(bytes.size / 4)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
            return out
        }

        companion object {
            private fun stubProxy(): AudioSink = Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                    "getSkipSilenceEnabled" -> false
                    "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    "handleBuffer" -> true
                    "isEnded", "hasPendingData", "supportsFormat" -> false
                    "getCurrentPositionUs" -> 0L
                    else -> null
                }
            } as AudioSink
        }
    }

    @Test fun audioDspConfigPersistsInPlaybackPreferences() {
        val store = mutableMapOf<String, Any?>()
        fun open(): PlaybackPreferences {
            val prefs = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
            ) { proxy, method, args ->
                val key = args?.firstOrNull() as? String
                when (method.name) {
                    "edit" -> proxy
                    "contains" -> store.containsKey(key)
                    "getString", "getBoolean", "getInt", "getFloat" -> store[key] ?: args!![1]
                    "putString", "putBoolean", "putInt" -> proxy.also { store[key!!] = args!![1] }
                    "remove" -> proxy.also { store.remove(key) }
                    "apply" -> null
                    else -> error(method.name)
                }
            } as SharedPreferences
            return PlaybackPreferences(prefs, null)
        }

        val first = open()
        val updated = AudioDspConfig(
            crossfeed = CrossfeedMode.Strong,
            monoDownmix = true,
            balance = 0.4f,
            replayGainPreampDb = -2.5f,
            untaggedPreampDb = -6.0f,
            preventClipping = false,
            skipSilence = true,
            silenceThresholdDb = -38f,
            silenceMinMs = 600,
            usbExclusiveMode = true
        )
        first.setDsp(updated)
        first.replay(ReplayGain.Track)

        val reopened = open()
        assertEquals(updated, reopened.dsp.value)
        val merged = reopened.effectiveSound()
        assertEquals(ReplayGain.Track, merged.gain)
        assertEquals(CrossfeedMode.Strong, merged.crossfeed)
        assertEquals(CrossfeedMode.Off, merged.effectiveCrossfeed)
        assertTrue(merged.monoDownmix)
        assertEquals(0.4f, merged.balance, 0.0001f)
        assertEquals(-2.5f, merged.replayGainPreampDb, 0.0001f)
        assertEquals(-6.0f, merged.untaggedPreampDb, 0.0001f)
        assertFalse(merged.preventClipping)
        assertTrue(merged.skipSilence)
        assertEquals(-38f, merged.silenceThresholdDb, 0.0001f)
        assertEquals(600, merged.silenceMinMs)
    }

    @Test fun softKneeLimiterPreventsHardClippingOnHighResFloatPath() {
        val output = StubSink()
        val gain = PlaybackSound.GainProcessor()
        val sink = PrecisionAudioSink(
            output,
            gain,
            PrecisionAudioSink.FloatSupport { _, _ -> true },
            PrecisionAudioSink.DirectSupport { _, _, _ -> PrecisionAudioSink.UsbDirectProbe(false, false, null, null) }
        )
        gain.frame = SoundFrame(
            SoundSettings(
                gain = ReplayGain.Track,
                replayGainPreampDb = 6.0206f,
                preventClipping = true
            ),
            emptyMap(),
            Track("t", "Song", "", "", "", loudness = Loudness(trackGain = 0.0)),
            Loudness(),
            1L
        )
        val fmt = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(96000)
            .setChannelCount(2)
            .build()
        sink.configure(fmt, 0, null)

        val input = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.6f).putFloat(0.6f)
            .putFloat(0.9f).putFloat(-0.9f)
        input.flip()
        assertTrue(sink.handleBuffer(input, 0L, 1))
        val out = output.floats()
        // Both boosted frames (1.2 and 1.8) remain strictly < 1.0 and distinct (soft knee, no flat hard-clip)
        assertTrue(out[0] > 0.95f && out[0] < 1.0f)
        assertTrue(out[2] > out[0] && out[2] < 1.0f)
        assertEquals(-out[2], out[3], 0.0001f)
    }

    @Test fun usbExclusiveModeBypassesDspWhenSupportedAndFallsBackWhenUnsupported() {
        val output = StubSink()
        val gain = PlaybackSound.GainProcessor()
        gain.usbExclusiveMode = true
        gain.frame = SoundFrame(
            SoundSettings(
                gain = ReplayGain.Track,
                monoDownmix = true,
                balance = -1.0f
            ),
            emptyMap(),
            Track("t", "Song", "", "", "", loudness = Loudness(trackGain = -6.0)),
            Loudness(),
            1L
        )
        val fmt = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(96000)
            .setChannelCount(2)
            .build()

        // Supported USB DAC -> bitPerfectBypass active, samples pass untouched
        val directSink = PrecisionAudioSink(
            output,
            gain,
            PrecisionAudioSink.FloatSupport { _, _ -> true },
            PrecisionAudioSink.DirectSupport { _, _, _ ->
                PrecisionAudioSink.UsbDirectProbe(true, true, "Chord Mojo", null)
            }
        )
        directSink.configure(fmt, 0, null)
        assertTrue(gain.bitPerfectBypass)
        assertTrue(gain.usbOutput.value.connected)
        assertEquals("Chord Mojo", gain.usbOutput.value.deviceName)
        assertNull(gain.usbOutput.value.fallbackReason)
        assertEquals(96000, gain.usbOutput.value.sampleRateHz)
        assertEquals(32, gain.usbOutput.value.bitDepth)

        val pcm = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.75f).putFloat(-0.25f)
        pcm.flip()
        assertTrue(directSink.handleBuffer(pcm, 0L, 1))
        assertArrayEquals(floatArrayOf(0.75f, -0.25f), output.floats(), 0f)

        // Unsupported USB DAC -> safely falls back, runs mono + balance + RG DSP, exposes fallback reason
        output.written.reset()
        val fallbackSink = PrecisionAudioSink(
            output,
            gain,
            PrecisionAudioSink.FloatSupport { _, _ -> true },
            PrecisionAudioSink.DirectSupport { _, _, _ ->
                PrecisionAudioSink.UsbDirectProbe(false, true, "Generic USB", "DAC does not support 96 kHz direct")
            }
        )
        fallbackSink.configure(fmt, 0, null)
        assertFalse(gain.bitPerfectBypass)
        assertTrue(gain.usbOutput.value.connected)
        assertEquals("DAC does not support 96 kHz direct", gain.usbOutput.value.fallbackReason)

        val pcm2 = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.8f).putFloat(0.0f)
        pcm2.flip()
        assertTrue(fallbackSink.handleBuffer(pcm2, 0L, 1))
        val fallbackOut = output.floats()
        // Mono (0.4, 0.4) -> balance -1.0 -> (0.4 * rg, 0.0)
        assertTrue(fallbackOut[0] > 0.15f && fallbackOut[0] < 0.3f)
        assertEquals(0f, fallbackOut[1], 0.0001f)
    }

    private fun StubSink.withUsb(gain: PlaybackSound.GainProcessor) = PrecisionAudioSink(
        this, gain, PrecisionAudioSink.FloatSupport { _, _ -> true },
        PrecisionAudioSink.DirectSupport { _, _, _ ->
            probes++
            PrecisionAudioSink.UsbDirectProbe(true, true, "Test DAC", null)
        }
    )

    private fun usbFormat() = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_24BIT).setSampleRate(96000).setChannelCount(2).build()

    @Test fun usbReportsTheAcceptedPcmOnPaddingTranscodingAndRejectedDirectConfiguration() {
        val output = StubSink()
        val gain = PlaybackSound.GainProcessor().apply { usbExclusiveMode = true }
        val sink = output.withUsb(gain)
        val fmt = usbFormat()
        sink.configure(fmt, 0, null)
        assertTrue(gain.usbOutput.value.bitPerfectActive)
        assertEquals(24, gain.usbOutput.value.bitDepth)

        fun assertFallback(pcm: Int, depth: Int) {
            assertEquals(pcm, output.lastFormat?.pcmEncoding)
            val state = gain.usbOutput.value
            assertFalse(state.bitPerfectActive)
            assertFalse(gain.bitPerfectBypass)
            assertEquals(depth, state.bitDepth)
            assertNotNull(state.fallbackReason)
        }
        output.support = AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
        sink.configure(fmt.buildUpon().setEncoderPadding(16).build(), 0, null)
        assertFallback(C.ENCODING_PCM_16BIT, 16)
        sink.configure(fmt, 0, null)
        assertFallback(C.ENCODING_PCM_FLOAT, 32)

        output.support = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        output.rejectEncoding = C.ENCODING_PCM_24BIT
        sink.configure(fmt, 0, null)
        assertFallback(C.ENCODING_PCM_FLOAT, 32)
        repeat(2) { assertTrue(sink.handleBuffer(ByteBuffer.allocate(6), 0, 1)) }
        assertEquals(4, output.probes)
    }

    @Test fun usbClearsStaleStateWhenFallbackCannotConfigure() {
        val output = StubSink()
        val gain = PlaybackSound.GainProcessor().apply { usbExclusiveMode = true }
        val sink = output.withUsb(gain)
        sink.configure(usbFormat(), 0, null)
        assertTrue(gain.bitPerfectBypass)
        output.rejectEncoding = C.ENCODING_PCM_16BIT
        assertThrows(AudioSink.ConfigurationException::class.java) {
            sink.configure(usbFormat().buildUpon().setEncoderDelay(16).build(), 0, null)
        }
        assertEquals(UsbDacState(), gain.usbOutput.value)
        assertFalse(gain.bitPerfectBypass)
    }

    @Test fun usbPlaybackFallsBackOnceAndRechecksWhenRouteOrPreferenceChanges() {
        val output = StubSink()
        val gain = PlaybackSound.GainProcessor().apply { usbExclusiveMode = true }
        val sink = output.withUsb(gain)
        sink.configure(usbFormat(), 0, null)
        output.rejectStart = true
        fun write() = assertTrue(sink.handleBuffer(ByteBuffer.allocate(6), 0L, 1))
        write()
        assertFalse(gain.usbOutput.value.bitPerfectActive)
        assertEquals(32, gain.usbOutput.value.bitDepth)
        assertEquals(8, output.written.size())
        write()
        assertEquals(1, output.probes)
        gain.usbRouteRevision++
        write()
        assertEquals(2, output.probes)
        assertTrue(gain.usbOutput.value.bitPerfectActive)
        gain.usbExclusiveMode = false
        write()
        assertFalse(gain.usbOutput.value.bitPerfectActive)
        assertEquals(32, gain.usbOutput.value.bitDepth)
    }

    @Test fun livePreampEditUpdatesScaleWhileDelayedAnalysisStillCannotDuck() = runBlocking {
        val late = CompletableDeferred<Loudness>()
        val gain = PlaybackSound.GainProcessor()
        val a = Track("a", "First", "", "", "")
        val controller = SoundController(this, { late.await() }) { gain.frame = it }
        val stream = StreamSound(a)
        val fmt = Format.Builder().setCustomData(stream).build()
        gain.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        gain.flush()
        gain.bind(fmt)

        val initial = SoundSettings(gain = ReplayGain.Track)
        controller.update(a, null, initial, null, true, true)
        assertEquals(1.0, gain.currentSettings().scale, 0.0)

        // Late analysis arrives -> must NOT duck audible occurrence
        late.complete(Loudness(trackGain = -12.0412))
        yield()
        assertEquals(1.0, gain.currentSettings().scale, 0.0)

        // User explicitly adjusts preamp -> DOES update scale immediately
        controller.update(a, null, initial.copy(replayGainPreampDb = 6.0206f), null, false, true)
        assertEquals(0.5, gain.currentSettings().scale, 0.001)
    }
}
