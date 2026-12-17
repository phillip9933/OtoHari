package app.otohari.playback;

import static org.junit.Assert.assertEquals;

import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.util.List;
import org.junit.Test;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class PlaybackSoundTest {
    private static MediaCodecInfo decoder(String name) {
        return MediaCodecInfo.newInstance(name, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_FLAC,
                null, false, true, false, false, false);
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
}
