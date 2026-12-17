package app.otohari.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import app.otohari.core.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class StreamSoundTest {
    private val a = Track("a", "First", "", "", "")
    private val b = a.copy(id = "b", title = "Second")
    private val on = SoundSettings(ReplayGain.Track)
    private val gain = PlaybackSound.GainProcessor()

    private fun render(expected: Int) {
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            .putShort(16384).putShort(-16384)
        input.flip()
        gain.queueInput(input)
        val samples = gain.output
        assertEquals(expected, samples.short.toInt())
        assertEquals(-expected, samples.short.toInt())
    }

    @Test fun smartFadePrefetchesBodyReferenceEvenWhenReplayGainIsOff() = runBlocking {
        var snapshot: SoundFrame? = null
        val output = SoundController(this, { Loudness(if (it == "a") -6.0 else -10.0) }) { snapshot = it }
        output.update(a, b, SoundSettings(), null, true, true, smart = true)
        yield()
        val frame = requireNotNull(snapshot)
        assertEquals(-6.0, frame.loudness(a).trackGain!!, 0.0)
        assertEquals(-10.0, frame.loudness(b).trackGain!!, 0.0)
        assertEquals(1.0, frame.resolve(null, Loudness()).scale, 0.0)
    }

    @Test fun firstSamplesFollowDecoderBeforeClockChanges() = runBlocking {
        val late = CompletableDeferred<Loudness>()
        val output = SoundController(this, { if (it == "a") late.await() else Loudness(-12.0412) }) { gain.frame = it }
        output.update(a, b, on, Loudness(-6.0206), true, true)
        yield()
        gain.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        gain.flush()
        gain.bind(Format.Builder().build())
        render(8192)
        val source = StreamSound(b)
        gain.bind(Format.Builder().setCustomData(source).build())
        render(4096)
        late.complete(Loudness(-20.0))
        yield()
        render(4096)
        output.update(b, null, on, null, true, true)
        render(4096)
        assertEquals(source.occurrence, gain.currentSettings().occurrence)
        gain.bind(Format.Builder().setCustomData(StreamSound(b)).build())
        assertNotEquals(source.occurrence, gain.currentSettings().occurrence)
        render(4096)
    }

    @Test fun tagsBelongToTheirStreamAndFailedPrefetchCanRetry() = runBlocking {
        var attempts = 0
        val output = SoundController(this, {
            if (it == "a") Loudness(-20.0) else {
                if (++attempts == 1) error("Transient")
                Loudness(-6.0206)
            }
        }) { gain.frame = it }
        output.update(a, b, on, Loudness(-3.0), true, true)
        yield()
        val source = StreamSound(b)
        assertEquals(.25, gain.frame.resolve(source, Loudness(-12.0412)).scale, .00001)
        output.update(b, b, on, null, true, true)
        yield()
        assertEquals(2, attempts)
        assertEquals(.5, gain.frame.resolve(source, Loudness(-12.0412)).scale, .00001)
        output.update(b, b, SoundSettings(), null, false, true)
        assertEquals(1.0, gain.frame.resolve(source, Loudness(-12.0412)).scale, 0.0)
    }

    @Test fun delayedAnalysisCannotDuckTheAudibleOccurrence() = runBlocking {
        val late = CompletableDeferred<Loudness>()
        val output = SoundController(this, { late.await() }) { gain.frame = it }
        output.update(a, null, on, null, true, true)
        val first = StreamSound(a)
        val format = Format.Builder().setCustomData(first).build()
        gain.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        gain.flush()
        gain.bind(format)
        render(16384)
        late.complete(Loudness(-12.0412, albumGain = -6.0206))
        yield()
        assertEquals(.25, gain.frame.resolve(first, Loudness()).scale, .00001)
        render(16384)
        gain.bind(format)
        render(16384)
        output.update(a, null, on.copy(enabled = true, levels = List(10) { 1 }), null, false, true)
        assertEquals(List(10) { 1 }, gain.currentSettings().levels)
        assertEquals(1.0, gain.currentSettings().scale, 0.0)
        output.update(a, null, SoundSettings(ReplayGain.Album), null, false, true)
        assertEquals(.5, gain.currentSettings().scale, .00001)
        output.update(a, null, SoundSettings(), null, false, true)
        assertEquals(1.0, gain.currentSettings().scale, 0.0)
        output.update(a, null, on, null, true, true)
        gain.bind(Format.Builder().setCustomData(StreamSound(a)).build())
        render(4096)
    }
}
