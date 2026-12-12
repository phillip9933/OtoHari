package app.droppedneedle.mobile;

import static org.junit.Assert.assertEquals;

import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.util.List;
import org.json.JSONObject;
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

    @Test
    public void gainUsesAlbumOrTrackAndCapsBoostAtTheTaggedPeak() throws Exception {
        JSONObject tags = new JSONObject()
                                  .put("replayGainAlbumDb", -6.0206)
                                  .put("replayGainTrackDb", 6.0206)
                                  .put("replayGainTrackPeak", 0.8);
        assertEquals(1, PlaybackSound.factor("off", tags, null), 0.0001);
        assertEquals(0.5, PlaybackSound.factor("album", tags, null), 0.0001);
        assertEquals(1.25, PlaybackSound.factor("track", tags, null), 0.0001);
        tags.remove("replayGainAlbumDb");
        assertEquals(1.25, PlaybackSound.factor("album", tags, null), 0.0001);
        assertEquals(1, PlaybackSound.factor("track", new JSONObject(), null), 0.0001);
    }
    @Test
    public void embeddedTagsWorkWhenTheServerHasNoGainTags() {
        JSONObject file = new JSONObject();
        PlaybackSound.parseTag(file, "replaygain_track_gain", "-6.0206 dB");
        PlaybackSound.parseTag(file, "replaygain_album_gain", "NaN");
        assertEquals(0.5, PlaybackSound.factor("album", new JSONObject(), file), 0.0001);
    }
}
