package app.droppedneedle.mobile;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.Context;
import android.media.AudioTrack;
import android.os.SystemClock;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.common.io.ByteStreams;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
@RunWith(AndroidJUnit4.class)
public final class AlacOfflinePlaybackTest {
    private static final String BASE = "https://offline.example/dn";
    private static final String STREAM = BASE + "/api/v3/stream/local/alac-test";
    private final Instrumentation instrument = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrument.getTargetContext();

    @Test public void playsAnOriginal16BitAlacDownloadOffline() throws Exception {
        playOriginal("tone-alac-16.m4a", true, 44_100, 1);
    }

    @Test public void playsAnOriginal24BitStereoAlacCacheEntryOffline() throws Exception {
        playOriginal("tone-alac-24.m4a", false, 32_000, 2);
    }

    private void playOriginal(String fixture, boolean pinned, int sampleRate, int channels) throws Exception {
        assertTrue("The APK must include an ALAC software decoder", FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_ALAC));
        byte[] bytes;
        try (InputStream file = instrument.getContext().getAssets().open("offline/" + fixture)) {
            bytes = ByteStreams.toByteArray(file);
        }
        JSONObject track = new JSONObject().put("id", "alac-test").put("title", "Tone")
                .put("artist", "Test artist").put("album", "Test album")
                .put("streamUrl", STREAM).put("format", "alac");
        OfflineStore store = OfflineStore.forUser(context, BASE, UUID.randomUUID().toString());
        JSONArray ids = new JSONArray().put("alac-test");
        store.configure(store.options().put("autoCache", true).put("unmeteredOnly", false));
        try {
            try (OfflineStore.Capture file = store.begin(track, pinned, bytes.length)) {
                assertNotNull("Eligible test audio must be retained", file);
                file.write(bytes, 0, bytes.length);
                file.finish("audio/mp4");
            }
            store.configure(store.options().put("offlineOnly", true));
            assertNotNull(store.playable(STREAM));
            OfflineDataSource.Library library = new OfflineDataSource.Library() {
                @Override public OfflineStore store() { return store; }
                @Override public JSONObject metadata(String id) { return track; }
            };
            AtomicInteger networkAttempts = new AtomicInteger();
            ConversionSource source = new ConversionSource(timeline -> new OfflineDataSource(library, () -> {
                networkAttempts.incrementAndGet();
                throw new AssertionError("Offline ALAC attempted network access");
            }, timeline));
            AtomicReference<AudioTrack> output = new AtomicReference<>();
            CompletableFuture<Boolean> ended = new CompletableFuture<>();
            ExoPlayer[] player = new ExoPlayer[1];
            PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
            instrument.runOnMainSync(() -> {
                player[0] = new ExoPlayer.Builder(context,
                        PlaybackSound.renderers(context, gain, output::set))
                        .setMediaSourceFactory(source).build();
                player[0].setVolume(0f);
                player[0].addListener(new Player.Listener() {
                    @Override public void onPlaybackStateChanged(int state) {
                        if (state == Player.STATE_ENDED) ended.complete(true);
                    }

                    @Override public void onPlayerError(PlaybackException failure) {
                        ended.completeExceptionally(failure);
                    }
                });
                player[0].setMediaItem(new MediaItem.Builder().setMediaId("alac-test").setUri(STREAM)
                        .setTag(track).build());
                player[0].prepare();
                player[0].play();
            });
            try {
                awaitPlayingOutput(player[0], output, gain.meter, ended, 0);
                instrument.runOnMainSync(() -> {
                    assertNotNull(player[0].getAudioFormat());
                    assertEquals(MimeTypes.AUDIO_ALAC, player[0].getAudioFormat().sampleMimeType);
                    assertEquals(sampleRate, output.get().getSampleRate());
                    assertEquals(channels, output.get().getChannelCount());
                    assertTrue(player[0].isCurrentMediaItemSeekable());
                    player[0].seekTo(800);
                });
                awaitPlayingOutput(player[0], output, gain.meter, ended, 800);
                assertTrue(ended.get(8, TimeUnit.SECONDS));
                assertEquals(0, networkAttempts.get());
                assertEquals(pinned ? "downloaded" : "cached", source.delivery(track).getString("source"));
            } finally {
                instrument.runOnMainSync(() -> player[0].release());
            }
        } finally {
            store.remove(ids);
        }
    }

    private void awaitPlayingOutput(ExoPlayer player, AtomicReference<AudioTrack> output,
            DecodedLevelMeter meter, CompletableFuture<Boolean> ended, long afterMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        boolean[] played = new boolean[1];
        while (SystemClock.elapsedRealtime() < deadline && !ended.isDone()) {
            instrument.runOnMainSync(() -> {
                AudioTrack audio = output.get();
                if (!player.isPlaying()) return;
                long now = System.nanoTime();
                long levels = meter.read(now);
                int[] bands = meter.spectrum(true, now);
                played[0] = player.getCurrentPosition() > afterMs + 50
                        && audio != null && audio.getPlaybackHeadPosition() > 0
                        && levels > 0 && bands != null && java.util.Arrays.stream(bands).anyMatch(value -> value > 0);
            });
            if (played[0]) return;
            Thread.sleep(25);
        }
        if (ended.isCompletedExceptionally()) ended.get();
        fail("No decoded audio and live spectrum reached Android after " + afterMs + " ms");
    }
}
