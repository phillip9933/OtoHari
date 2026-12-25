package app.otohari.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import app.otohari.core.CrossfeedMode;
import app.otohari.core.Loudness;
import app.otohari.core.SoundSettings;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class PlaybackSoundTest {
    private static MediaCodecInfo decoder(String name) {
        return MediaCodecInfo.newInstance(name, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_FLAC,
                null, false, true, false, false, false);
    }

    private static ByteBuffer stereoPcm16(short[] interleaved) {
        ByteBuffer buf = ByteBuffer.allocateDirect(interleaved.length * 2).order(ByteOrder.nativeOrder());
        for (short s : interleaved) buf.putShort(s);
        buf.flip();
        return buf;
    }

    private static short[] readShorts(ByteBuffer buf) {
        short[] out = new short[buf.remaining() / 2];
        buf.asShortBuffer().get(out);
        return out;
    }

    @Test
    public void samsungFlacUsesAndroidDecoderWithoutChangingTheCachedList() {
        MediaCodecInfo samsung = decoder("c2.sec.flac.decoder");
        MediaCodecInfo legacy = decoder("OMX.SEC.flac.dec");
        MediaCodecInfo android = decoder("c2.android.flac.decoder");
        MediaCodecInfo google = decoder("OMX.google.flac.decoder");
        List<MediaCodecInfo> original = List.of(samsung, legacy, android);
        assertEquals(List.of(android, samsung, legacy), PlaybackSound.preferPlatformFlac(MimeTypes.AUDIO_FLAC, original));
        assertEquals(List.of(google, legacy), PlaybackSound.preferPlatformFlac(MimeTypes.AUDIO_FLAC, List.of(legacy, google)));
        assertEquals(original, PlaybackSound.preferPlatformFlac(MimeTypes.AUDIO_MPEG, original));
    }

    @Test
    public void flacKeepsDeviceOrderWhenNoWorkaroundIsAvailableOrNeeded() {
        MediaCodecInfo samsung = decoder("c2.sec.flac.decoder");
        MediaCodecInfo vendor = decoder("c2.vendor.flac.decoder");
        MediaCodecInfo android = decoder("c2.android.flac.decoder");
        for (List<MediaCodecInfo> codecs : List.of(List.<MediaCodecInfo>of(), List.of(samsung),
                List.of(samsung, vendor), List.of(vendor, android), List.of(android, samsung))) {
            assertEquals(codecs, PlaybackSound.preferPlatformFlac(MimeTypes.AUDIO_FLAC, codecs));
        }
    }

    @Test
    public void monoDownmixAndBalanceAndBitPerfectBypassInGainProcessor() throws Exception {
        PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
        gain.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        gain.flush();

        // Mono downmix: (16000 + 0) / 2 = 8000 on both channels
        gain.frame = new SoundFrame(
                new SoundSettings(app.otohari.core.ReplayGain.Off, false, new SoundSettings().getLevels(),
                        CrossfeedMode.Natural, true, 0.0f, 0f, 0f, true, false, -46f, 300),
                Collections.emptyMap(), null, new Loudness(), 1L);
        gain.queueInput(stereoPcm16(new short[]{16000, 0, -12000, 4000}));
        short[] monoOut = readShorts(gain.getOutput());
        assertEquals(8000, monoOut[0]);
        assertEquals(8000, monoOut[1]);
        assertEquals(-4000, monoOut[2]);
        assertEquals(-4000, monoOut[3]);

        // L/R balance: -0.5 -> Left 1.0, Right 0.5
        gain.frame = new SoundFrame(
                new SoundSettings(app.otohari.core.ReplayGain.Off, false, new SoundSettings().getLevels(),
                        CrossfeedMode.Off, false, -0.5f, 0f, 0f, true, false, -46f, 300),
                Collections.emptyMap(), null, new Loudness(), 2L);
        gain.queueInput(stereoPcm16(new short[]{16000, 16000}));
        short[] balOut = readShorts(gain.getOutput());
        assertEquals(16000, balOut[0]);
        assertEquals(8000, balOut[1]);

        // USB bit-perfect bypass passes original stereo samples untouched despite DSP settings
        gain.bitPerfectBypass = true;
        gain.queueInput(stereoPcm16(new short[]{16000, -12000}));
        short[] bypassOut = readShorts(gain.getOutput());
        assertEquals(16000, bypassOut[0]);
        assertEquals(-12000, bypassOut[1]);
    }

    @Test
    public void crossfeedBlendsLowFrequencyOppositeChannelAfterDelay() throws Exception {
        PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
        gain.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        gain.flush();
        gain.frame = new SoundFrame(
                new SoundSettings(app.otohari.core.ReplayGain.Off, false, new SoundSettings().getLevels(),
                        CrossfeedMode.Natural, false, 0.0f, 0f, 0f, true, false, -46f, 300),
                Collections.emptyMap(), null, new Loudness(), 10L);

        // Drive hard-panned left signal (0.5 on L, 0 on R) for 10 ms (480 frames)
        short[] input = new short[480 * 2];
        for (int i = 0; i < 480; i++) {
            input[i * 2] = 16384;
            input[i * 2 + 1] = 0;
        }
        gain.queueInput(stereoPcm16(input));
        short[] out = readShorts(gain.getOutput());
        // Right ear starts at 0 during ITD delay (~12 samples), then receives delayed low-pass crossfeed
        assertEquals(0, out[1]);
        assertTrue("Expected non-zero crossfeed energy in right channel", out[(479 * 2) + 1] > 1000);
    }

    @Test
    public void silenceSkippingDropsExtendedSilenceWithClickFreeRamps() throws Exception {
        PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
        int rate = 10000; // 100 frames per 10 ms, 1500 frames = 150 ms
        gain.configure(new AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT));
        gain.flush();
        gain.frame = new SoundFrame(
                new SoundSettings(app.otohari.core.ReplayGain.Off, false, new SoundSettings().getLevels(),
                        CrossfeedMode.Off, false, 0.0f, 0f, 0f, true, true, -46f, 150),
                Collections.emptyMap(), null, new Loudness(), 20L);

        // 500 frames tone + 3000 frames (300 ms) silence + 500 frames tone = 4000 input frames
        int totalFrames = 4000;
        short[] input = new short[totalFrames * 2];
        for (int i = 0; i < 500; i++) {
            short v = (short) (16000 * Math.sin(2 * Math.PI * 200 * i / rate));
            input[i * 2] = v;
            input[i * 2 + 1] = v;
        }
        for (int i = 3500; i < 4000; i++) {
            short v = 16000;
            input[i * 2] = v;
            input[i * 2 + 1] = v;
        }

        gain.queueInput(stereoPcm16(input));
        short[] out = readShorts(gain.getOutput());
        int outFrames = out.length / 2;
        // 150 ms (1500 frames) of the 300 ms silence should be dropped (keeping ~2500 frames)
        assertTrue("Expected silence frames to be dropped, got " + outFrames, outFrames < 2600 && outFrames >= 2450);
        assertEquals(1500L, gain.skippedFramesCount());

        // Verify the first resumed tone sample ramps up gently from near 0 (click-free 10 ms fade-in)
        int resumeIdx = outFrames - 500;
        assertTrue("Expected smooth fade-in ramp at resume, got " + out[resumeIdx * 2], out[resumeIdx * 2] < 2000);
        assertTrue("Expected full level after fade-in ramp", out[(outFrames - 1) * 2] > 15000);
    }
}
