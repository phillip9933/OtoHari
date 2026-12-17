package androidx.media3.decoder.ffmpeg;

import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_NO;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION;
import static org.junit.Assert.assertEquals;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Metadata;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
@RunWith(AndroidJUnit4.class)
public final class AlacReuseTest {
    @Test public void onlyUntrimmedTracksWithTheSameDecoderSetupShareTheDecoder() {
        FfmpegAudioRenderer renderer = new FfmpegAudioRenderer(null, null,
                new DefaultAudioSink.Builder(InstrumentationRegistry.getInstrumentation().getTargetContext()).build());
        // ALACSpecificConfig of the synthetic 44.1 kHz mono, 16-bit test asset.
        byte[] cookie = {0, 0, 16, 0, 0, 16, 40, 10, 14, 1, 0, 0, 0, 0, 32, 4,
                0, 10, (byte) 196, 64, 0, 0, (byte) 172, 68};
        Format first = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_ALAC).setSampleRate(44100)
                .setChannelCount(1).setInitializationData(Collections.singletonList(cookie)).build();
        Format second = first.buildUpon().setId("next").setAverageBitrate(250000).build();
        assertEquals(REUSE_RESULT_YES_WITHOUT_RECONFIGURATION, renderer.canReuseDecoder("alac", first, second).result);
        Object occurrence = new Object();
        Format tagged = first.buildUpon().setCustomData(occurrence).build();
        assertEquals(REUSE_RESULT_YES_WITHOUT_RECONFIGURATION, renderer.canReuseDecoder(
                "alac", tagged, second.buildUpon().setCustomData(occurrence).build()).result);
        assertEquals(REUSE_RESULT_NO, renderer.canReuseDecoder(
                "alac", tagged, second.buildUpon().setCustomData(new Object()).build()).result);
        byte[] changed = cookie.clone();
        changed[5] = 24;
        Format[] incompatible = {
                second.buildUpon().setMetadata(new Metadata()).build(),
                second.buildUpon().setInitializationData(Collections.singletonList(changed)).build(),
                second.buildUpon().setInitializationData(Collections.emptyList()).build(),
                second.buildUpon().setChannelCount(2).build(), second.buildUpon().setSampleRate(48000).build(),
                second.buildUpon().setEncoderDelay(32).build(), second.buildUpon().setEncoderPadding(23).build(),
                second.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build()
        };
        for (Format other : incompatible) {
            assertEquals(REUSE_RESULT_NO, renderer.canReuseDecoder("alac", first, other).result);
            assertEquals(REUSE_RESULT_NO, renderer.canReuseDecoder("alac", other, first).result);
        }
    }
}
