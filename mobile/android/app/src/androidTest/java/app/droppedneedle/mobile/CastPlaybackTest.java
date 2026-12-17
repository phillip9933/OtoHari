package app.droppedneedle.mobile;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.Context;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.os.SystemClock;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.cast.MediaLoadRequestData;
import java.io.File;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class CastPlaybackTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private RoutedPlayer player;

    private static MediaItem song(String id) throws Exception {
        return new MediaItem.Builder().setMediaId(id).setUri("https://dn.example/api/v3/stream/local/" + id)
                .setTag(new JSONObject().put("duration", 120)).setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(id).setArtist("Fixture").setAlbumTitle("Only on this device").build()).build();
    }
    private void await(String description, BooleanSupplier condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + 6500;
        do {
            CompletableFuture<Boolean> result = new CompletableFuture<>();
            instrumentation.runOnMainSync(() -> result.complete(condition.getAsBoolean()));
            if (result.get(2, TimeUnit.SECONDS)) return;
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < end);
        fail(description);
    }

    @Test public void realPlayerCastsMediaControlsAndQueueToALoopbackRenderer() throws Exception {
        File sample = File.createTempFile("dn-cast", ".mp3", context.getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(sample)) {
            stream.write("ID3fixture".getBytes(StandardCharsets.US_ASCII));
        }
        try (SyntheticSpeaker speaker = new SyntheticSpeaker()) {
            DlnaRenderer device = speaker.describe();
            MediaItem first = song("First"), next = song("Second").buildUpon()
                    .setTag(new Object()).setMediaMetadata(new MediaMetadata.Builder()
                            .setTitle("Second").setDurationMs(180000L).build()).build();
            CompletableFuture<String> connected = new CompletableFuture<>();
            try {
                instrumentation.runOnMainSync(() -> {
                    player = new RoutedPlayer(context, new ExoPlayer.Builder(context).build(),
                            item -> CastRelay.fromFile(sample, "audio/mpeg"));
                    player.connect(device, connected::complete);
                });
                assertEquals("", connected.get(5, TimeUnit.SECONDS));
                instrumentation.runOnMainSync(() -> {
                    player.setMediaItems(Arrays.asList(first, next), 0, 0);
                    player.prepare();
                    player.play();
                });
                await("The selected speaker is playing", () -> speaker.state.equals("PLAYING") && player.isPlaying());
                assertEquals("D3f", speaker.sample);
                String firstUrl = speaker.uri;
                instrumentation.runOnMainSync(() -> {
                    assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.getDeviceInfo().playbackType);
                    assertFalse(player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME));
                    player.seekTo(42000);
                });
                await("Seek reached speaker", () -> speaker.time.equals("0:00:42"));
                instrumentation.runOnMainSync(() -> player.pause());
                await("Pause reached speaker", () -> speaker.state.equals("PAUSED_PLAYBACK") && !player.isPlaying());
                instrumentation.runOnMainSync(() -> { player.pauseRemoteAtEnd(true); player.play(); });
                await("The selected speaker resumed", () -> speaker.state.equals("PLAYING") && player.isPlaying());
                speaker.time = "0:01:59";
                await("The renderer reported the final second", () -> player.getCurrentPosition() >= 119000);
                speaker.state = "STOPPED";
                await("The renderer ended without advancing the queue", () -> !player.isPlaying()
                        && player.getPlaybackState() == Player.STATE_ENDED && !player.getPlayWhenReady());
                assertEquals(firstUrl, speaker.uri);
                speaker.duration = "NOT_IMPLEMENTED";
                instrumentation.runOnMainSync(() -> { assertEquals(0, player.getCurrentMediaItemIndex());
                    player.pauseRemoteAtEnd(false); player.seekToNextMediaItem(); player.play(); });
                await("Next item replaced the published media",
                        () -> !speaker.uri.equals(firstUrl) && speaker.state.equals("PLAYING") && player.getCurrentMediaItemIndex() == 1);
                assertEquals("Second", SyntheticSpeaker.element(speaker.metadata, "dc:title"));
                speaker.time = "0:00:15";
                await("Native item duration survives missing receiver duration",
                        () -> player.remoteDuration() == 180000 && player.getCurrentPosition() >= 15000);
                speaker.state = "STOPPED";
                await("External stop mid-song is not queue completion", () -> !player.getPlayWhenReady()
                        && player.getPlaybackState() == Player.STATE_READY && player.getCurrentMediaItemIndex() == 1);
                instrumentation.runOnMainSync(() -> player.play());
                await("Resume after external stop", () -> speaker.state.equals("PLAYING") && player.isPlaying());
                speaker.time = "0:02:59";
                await("The second occurrence is almost finished", () -> player.getCurrentPosition() >= 179000);
                speaker.state = "STOPPED";
                await("A natural finish retains play intent for Autoplay", () ->
                        player.getPlaybackState() == Player.STATE_ENDED && player.getPlayWhenReady());
                MediaItem continuation = song("Third");
                instrumentation.runOnMainSync(() -> {
                    player.addMediaItem(continuation);
                    player.seekToDefaultPosition(2);
                    player.prepare();
                });
                await("A late queue page plays without a second Play command",
                        () -> player.isPlaying() && player.getCurrentMediaItemIndex() == 2);
                assertEquals("Third", SyntheticSpeaker.element(speaker.metadata, "dc:title"));
                instrumentation.runOnMainSync(() -> player.disconnect(true, ""));
                await("Disconnect stopped the receiver", () -> speaker.state.equals("STOPPED"));
                instrumentation.runOnMainSync(() -> {
                    assertFalse(player.isPlaying());
                    assertEquals(2, player.getCurrentMediaItemIndex());
                    assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.getDeviceInfo().playbackType);
                });
            } finally {
                if (player != null) instrumentation.runOnMainSync(() -> player.release());
            }
        } finally { sample.delete(); }
    }

    @Test public void castVolumeSharesReceiverStateBetweenTheAppAndAndroidMediaSession() throws Exception {
        VolumeReceiver receiver = new VolumeReceiver();
        CompletableFuture<String> connected = new CompletableFuture<>();
        MediaSession[] mediaSession = new MediaSession[1];
        try {
            instrumentation.runOnMainSync(() -> {
                ExoPlayer local = new ExoPlayer.Builder(context).build();
                local.setVolume(0.6f);
                player = new RoutedPlayer(context, local, item -> null);
                mediaSession[0] = new MediaSession.Builder(context, player).build();
                player.connect(receiver, connected::complete);
            });
            MediaController system = new MediaController(context, mediaSession[0].getPlatformToken());
            assertEquals("", connected.get(8, TimeUnit.SECONDS));
            await("Android exposes adjustable remote volume", () -> {
                MediaController.PlaybackInfo info = system.getPlaybackInfo();
                return info != null && info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE
                        && info.getVolumeControl() == android.media.VolumeProvider.VOLUME_CONTROL_ABSOLUTE
                        && info.getCurrentVolume() == 40;
            });

            // The media session handles these platform adjustments for the hardware volume keys.
            system.adjustVolume(AudioManager.ADJUST_RAISE, 0);
            system.adjustVolume(AudioManager.ADJUST_RAISE, 0);
            await("Repeated key presses accumulate while the receiver response is pending",
                    () -> receiver.commands == 2 && player.getDeviceVolume() == 50);
            assertEquals(0.50, receiver.requestedLevel, 0.001);
            instrumentation.runOnMainSync(() -> receiver.report(0.50, false));
            system.adjustVolume(AudioManager.ADJUST_LOWER, 0);
            await("Lower reaches the active receiver", () -> receiver.commands == 3 && player.getDeviceVolume() == 45);
            assertEquals(0.45, receiver.requestedLevel, 0.001);
            instrumentation.runOnMainSync(() -> receiver.report(0.45, false));

            CompletableFuture<NetworkRenderer.Volume> knob = new CompletableFuture<>();
            instrumentation.runOnMainSync(() -> {
                try { knob.complete(player.playbackCastVolume(0.73)); }
                catch (Exception error) { knob.completeExceptionally(error); }
            });
            assertEquals(73, knob.get(2, TimeUnit.SECONDS).percent());
            assertEquals(0.73, receiver.requestedLevel, 0.001);
            instrumentation.runOnMainSync(() -> receiver.report(0.73, false));
            await("The system volume reflects the app slider", () -> system.getPlaybackInfo().getCurrentVolume() == 73);
            instrumentation.runOnMainSync(() -> receiver.report(0.27, false));
            await("A volume change from another Cast controller is shown locally",
                    () -> player.getDeviceVolume() == 27 && system.getPlaybackInfo().getCurrentVolume() == 27);
            instrumentation.runOnMainSync(() -> {
                player.disconnect(false, "");
                assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.getDeviceInfo().playbackType);
                assertEquals(0.6f, player.local.getVolume(), 0.001);
                assertNull(receiver.listener);
            });
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (mediaSession[0] != null) mediaSession[0].release();
                if (player != null) player.release();
            });
        }
    }

    @Test public void sonosSharesGroupVolumeBetweenNowPlayingAndAndroidMediaSession() throws Exception {
        CompletableFuture<String> connected = new CompletableFuture<>();
        MediaSession[] mediaSession = new MediaSession[1];
        try (SyntheticSpeaker speaker = new SyntheticSpeaker("RINCON_00112233445501400")) {
            speaker.groupVolumeService = true;
            DlnaRenderer device = speaker.describe();
            try {
                instrumentation.runOnMainSync(() -> {
                    var local = new ExoPlayer.Builder(context).build();
                    local.setVolume(0.6f);
                    player = new RoutedPlayer(context, local, item -> null);
                    mediaSession[0] = new MediaSession.Builder(context, player).build();
                    player.connect(device, connected::complete);
                });
                assertEquals("", connected.get(5, TimeUnit.SECONDS));
                MediaController system = new MediaController(context, mediaSession[0].getPlatformToken());
                await("Sonos reports adjustable Android media volume", () -> {
                    MediaController.PlaybackInfo info = system.getPlaybackInfo();
                    return info != null && info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE
                            && info.getVolumeControl() == android.media.VolumeProvider.VOLUME_CONTROL_ABSOLUTE
                            && info.getCurrentVolume() == 32;
                });
                system.adjustVolume(AudioManager.ADJUST_RAISE, 0);
                system.adjustVolume(AudioManager.ADJUST_RAISE, 0);
                await("Two volume-key presses reach the Sonos group", () -> speaker.groupVolume == 42);
                CompletableFuture<NetworkRenderer.Volume> knob = new CompletableFuture<>();
                instrumentation.runOnMainSync(() -> {
                    try { knob.complete(player.playbackCastVolume(0.23)); }
                    catch (Exception error) { knob.completeExceptionally(error); }
                });
                assertEquals(23, knob.get(2, TimeUnit.SECONDS).percent());
                await("Now Playing changes the Sonos group and Android control",
                        () -> speaker.groupVolume == 23 && system.getPlaybackInfo().getCurrentVolume() == 23);
                assertEquals(27, speaker.volume);
                speaker.groupVolume = 31;
                await("External volume changes appear in Android", () -> system.getPlaybackInfo().getCurrentVolume() == 31);
                instrumentation.runOnMainSync(() -> {
                    player.disconnect(false, "");
                    assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.getDeviceInfo().playbackType);
                    assertEquals(0.6f, player.local.getVolume(), 0.001f);
                });
            } finally {
                instrumentation.runOnMainSync(() -> {
                    if (mediaSession[0] != null) mediaSession[0].release();
                    if (player != null) player.release();
                });
            }
        }
    }

    @Test public void playAcknowledgementIsNotPlaybackAndASeekWarningIsNotDisconnect() throws Exception {
        File sample = File.createTempFile("dn-start", ".mp3", context.getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(sample)) {
            stream.write("ID3fixture".getBytes(StandardCharsets.US_ASCII));
        }
        VolumeReceiver receiver = new VolumeReceiver();
        CompletableFuture<String> connected = new CompletableFuture<>();
        MediaItem first = song("Initial");
        try {
            instrumentation.runOnMainSync(() -> {
                ExoPlayer local = new ExoPlayer.Builder(context).build();
                local.setMediaItem(first, 12000);
                local.setPlayWhenReady(true);
                player = new RoutedPlayer(context, local, item -> CastRelay.fromFile(sample, "audio/mpeg"));
                player.connect(receiver, connected::complete);
            });
            await("Wait for the receiver to start audio", () -> receiver.reads >= 2);
            instrumentation.runOnMainSync(() -> {
                assertFalse(connected.isDone());
                assertFalse(player.isPlaying());
                assertEquals(Player.STATE_BUFFERING, player.getPlaybackState());
                assertEquals(12000, player.getCurrentPosition());
            });
            receiver.state = "PLAYING";
            assertEquals("", connected.get(5, TimeUnit.SECONDS));
            await("Playback began, with seek warning", () -> player.isPlaying() && player.routeError().contains("seek"));
            receiver.state = "ERROR_OCCURRED";
            await("Audio failure is visible and pauses the queue", () -> !player.isPlaying()
                    && player.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL
                    && player.routeError().contains("speaker"));
        } finally {
            if (player != null) instrumentation.runOnMainSync(() -> player.release());
            sample.delete();
        }
    }

    @Test public void pausedCastKeepsResumePointWhenSeekRequiresPlay() throws Exception {
        File sample = File.createTempFile("dn-paused", ".mp3", context.getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(sample)) {
            stream.write("ID3fixture".getBytes(StandardCharsets.US_ASCII));
        }
        VolumeReceiver receiver = new VolumeReceiver();
        receiver.state = "PAUSED_PLAYBACK";
        receiver.canSeekAfterPlay = true;
        CompletableFuture<String> connected = new CompletableFuture<>();
        MediaItem first = song("Paused");
        try {
            instrumentation.runOnMainSync(() -> {
                ExoPlayer local = new ExoPlayer.Builder(context).build();
                local.setMediaItem(first, 42000);
                player = new RoutedPlayer(context, local, item -> CastRelay.fromFile(sample, "audio/mpeg"));
                player.connect(receiver, connected::complete);
            });
            assertEquals("", connected.get(5, TimeUnit.SECONDS));
            await("Paused receiver repeatedly reported zero", () -> receiver.reads >= 2);
            instrumentation.runOnMainSync(() -> {
                assertFalse(player.getPlayWhenReady());
                assertEquals("PAUSED_PLAYBACK", receiver.state);
                assertEquals(42000, player.getCurrentPosition());
                player.play();
            });
            await("Play restored the requested position", () -> player.isPlaying() && receiver.position == 42000);
        } finally {
            if (player != null) instrumentation.runOnMainSync(() -> player.release());
            sample.delete();
        }
    }

    private static final class VolumeReceiver extends NetworkRenderer implements NetworkRenderer.VolumeControl {
        volatile String state = "STOPPED";
        volatile int reads;
        volatile boolean canSeekAfterPlay;
        volatile long position;
        Runnable listener;
        Volume volume = new Volume(0.40, false);
        volatile double requestedLevel;
        volatile int commands;

        VolumeReceiver() {
            super(InetAddress.getLoopbackAddress(), InetAddress.getLoopbackAddress(), "Fixture Cast", "cast:fixture");
        }

        @Override VolumeControl volumeControl() { return this; }
        @Override public Volume readVolume() { return volume; }
        @Override public void setLevel(double level) { requestedLevel = level; commands++; }
        @Override public void setMuted(boolean muted) { report(volume.level(), muted); }
        @Override public void watchVolume(Runnable next) { listener = next; }
        void report(double level, boolean muted) {
            volume = new Volume(level, muted);
            if (listener != null) listener.run();
        }
        @Override void load(String url, String mime, String title, String artist, String album) {}
        @Override void play() { if (canSeekAfterPlay) state = "PLAYING"; }
        @Override void pause() {}
        @Override void seek(long ms) throws java.io.IOException {
            if (!canSeekAfterPlay || !"PLAYING".equals(state)) throw new java.io.IOException("Unsupported");
            position = ms;
        }
        @Override void stop() {}
        @Override Reading read() { reads++; return new Reading(state, "", position, 120000); }
    }

    @Test public void googleDefaultReceiverLoadContainsOnlyPhoneMediaAndTrackMetadata() {
        String uri = "http://192.0.2.17:53000/audio/synthetic.mp3";
        MediaLoadRequestData request = GoogleRenderer.request(uri, "audio/mpeg", "Song", "Artist", "Album");
        assertEquals(uri, request.getMediaInfo().getContentId());
        assertEquals("audio/mpeg", request.getMediaInfo().getContentType());
        assertEquals("Artist", request.getMediaInfo().getMetadata().getString(com.google.android.gms.cast.MediaMetadata.KEY_ARTIST));
        assertNull(request.getCredentials());
        assertNull(request.getCustomData());
        assertFalse(request.getAutoplay());
        assertEquals(com.google.android.gms.cast.CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID,
                new GoogleCastOptions().getCastOptions(context).getReceiverApplicationId());
    }
}
