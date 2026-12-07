package app.droppedneedle.mobile;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.FlacStreamMetadata;

/** Sample width of the selected audio stream, before the renderer converts it for output. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackStreamDepth {
    private static final int FLAC_STREAMINFO_OFFSET = 8;
    private static final int FLAC_STREAMINFO_LENGTH = 34;
    private static final int ALAC_CONFIG_LENGTH = 24;

    static int bits(Format format) {
        if (MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) && Util.isEncodingLinearPcm(format.pcmEncoding))
            return Util.getPcmFrameSize(format.pcmEncoding, 1) * 8;
        if (format.initializationData.isEmpty()) return 0;
        byte[] header = format.initializationData.get(0);
        if (MimeTypes.AUDIO_FLAC.equals(format.sampleMimeType)) {
            if (header.length < FLAC_STREAMINFO_OFFSET + FLAC_STREAMINFO_LENGTH
                    || header[0] != 'f' || header[1] != 'L' || header[2] != 'a' || header[3] != 'C'
                    || (header[4] & 0x7f) != 0 || header[5] != 0 || header[6] != 0
                    || header[7] != FLAC_STREAMINFO_LENGTH) return 0;
            int bits = new FlacStreamMetadata(header, FLAC_STREAMINFO_OFFSET).bitsPerSample;
            return bits >= 4 ? bits : 0;
        }
        // Media3 exposes ALACSpecificConfig with an optional channel layout, without the MP4 atom header.
        if (MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType)
                && (header.length == ALAC_CONFIG_LENGTH || header.length == 2 * ALAC_CONFIG_LENGTH)
                && header[4] == 0 && header[9] > 0) {
            int bits = header[5] & 0xff;
            return bits == 16 || bits == 20 || bits == 24 || bits == 32 ? bits : 0;
        }
        return 0;
    }

    private PlaybackStreamDepth() {}
}
