package app.droppedneedle.mobile;

import static org.junit.Assert.assertEquals;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import org.junit.Test;

public final class PlaybackStreamDepthTest {
    // The STREAMINFO block and codec configuration from two synthetic 24-bit tones.
    private static final byte[] FLAC = HexFormat.of().parseHex(
            "664c614300000022040004000000f1000181177001700002ee007a5a7580d61350c9b883532b7c3f7f30");
    private static final byte[] ALAC = HexFormat.of().parseHex("000010000018280a0e020000000060040017700000007d00");

    @Test public void readsTheBitDepthOfTheLosslessStream() {
        assertEquals(24, bits(MimeTypes.AUDIO_FLAC, FLAC));
        assertEquals(24, bits(MimeTypes.AUDIO_ALAC, ALAC));
    }

    @Test public void anUnavailableOrUnrelatedHeaderDoesNotReportADepth() {
        assertEquals(0, bits(MimeTypes.AUDIO_FLAC, Arrays.copyOf(FLAC, 21)));
        assertEquals(0, bits(MimeTypes.AUDIO_ALAC, new byte[24]));
        assertEquals(0, bits(MimeTypes.AUDIO_AAC, ALAC));
    }

    private static int bits(String mime, byte[] header) {
        return PlaybackStreamDepth.bits(new Format.Builder()
                .setSampleMimeType(mime).setInitializationData(Collections.singletonList(header)).build());
    }
}
