package app.droppedneedle.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.PowerManager;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.ForwardingSimpleBasePlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** The media session and the app share the same queue and transport, including on a renderer. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class RoutedPlayer extends ForwardingSimpleBasePlayer {
    interface Sources { CastRelay.Source forItem(MediaItem item); }
    final Player local;
    private final Sources sources;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final ExecutorService volumeIo = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::poll;
    private final Runnable idleTimeout = () -> disconnect(true, "The paused cast expired.");
    private final PowerManager.WakeLock networkPlayback;
    private boolean idleTimer, stopAtTrackEnd;
    private boolean waitingToPrepare;
    private long lastWake;
    private static final DeviceInfo REMOTE = new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build();
    private static final DeviceInfo ADJUSTABLE_REMOTE =
            new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(100).build();
    private static final double CAST_VOLUME_STEP = 0.05;
    private NetworkRenderer device;
    private NetworkRenderer.VolumeControl castVolumeControl;
    private NetworkRenderer.Volume castVolume;
    private boolean waitingForCastVolume;
    private final Runnable recheckCastVolume = () -> {
        waitingForCastVolume = false;
        reportCastVolume();
    };
    private CastRelay relay;
    private MediaItem item;
    private boolean working, wanted, ended, sawPlay, polling;
    // A Play acknowledgement only confirms that the command arrived. Do not advance
    // the listening clock until the receiver actually reports playing this song.
    private boolean awaitingPlay;
    private long playDeadline;
    private static final long START_TIMEOUT_MS = 15000;
    private static final String START_FAILED = "The speaker couldn’t play this song. Check Wi-Fi or try MP3 streaming.";
    private long position, at, duration;
    private volatile int connection, selection;
    private int failures, intent;
    private String media = "", lastOwned = "", error = "";
    private Consumer<String> pendingConnect;
    private BooleanSupplier hasQueueContinuation = () -> false;
    private Runnable continueQueue = () -> {};

    RoutedPlayer(Context context, Player local, Sources sources) {
        super(local);
        this.local = local;
        this.sources = sources;
        PowerManager power = context.getSystemService(PowerManager.class);
        networkPlayback = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OtoHari:cast-playback");
        networkPlayback.setReferenceCounted(false);
        local.addListener(new Listener() {
            @Override public void onEvents(Player player, Events events) {
                if (device != null && events.containsAny(EVENT_TIMELINE_CHANGED, EVENT_MEDIA_ITEM_TRANSITION))
                    syncTrack();
            }
        });
    }

    void pauseRemoteAtEnd(boolean enabled) { stopAtTrackEnd = enabled; }
    void setQueueContinuation(BooleanSupplier available, Runnable advance) {
        hasQueueContinuation = available;
        continueQueue = advance;
    }
    void refreshQueueCommands() { invalidateState(); }

    void setPausedQueue(List<MediaItem> items, int index, long positionMs) {
        waitingToPrepare = true;
        setMediaItems(items, index, positionMs);
    }
    Consumer<MediaItem> remoteAdvance;
    String destination() { return device == null ? "" : device.name; }
    String destinationKey() { return device == null ? "" : device.key; }
    int routeGeneration() { return connection; }
    String volumeRoute() { return connection + (device == null ? ":local" : ":remote"); }
    String routeError() { return error; }
    private long currentPosition() {
        long value = position + (wanted && !working && !awaitingPlay && !ended ? SystemClock.elapsedRealtime() - at : 0);
        return duration > 0 ? Math.min(duration, value) : value;
    }
    long remoteDuration() { return device == null ? 0 : duration; }
    private void anchor(long ms) { position = Math.max(0, ms); at = SystemClock.elapsedRealtime(); }

    private void updatePower() {
        // Natural queue end retains playWhenReady for asynchronous continuation,
        // but the receiver is idle until the next occurrence actually loads.
        boolean active = working || (wanted && !ended);
        if (device != null && active) {
            long now = SystemClock.elapsedRealtime();
            if (!networkPlayback.isHeld() || now - lastWake > 300_000) {
                networkPlayback.acquire(600_000);
                lastWake = now;
            }
        } else if (networkPlayback.isHeld()) networkPlayback.release();
        boolean idle = device != null && !active;
        if (idle != idleTimer) {
            idleTimer = idle;
            main.removeCallbacks(idleTimeout);
            if (idle) main.postDelayed(idleTimeout, 600_000);
        }
    }

    void connect(NetworkRenderer selected, Consumer<String> complete) {
        if (device != null || pendingConnect != null) { complete.accept("Stop the current cast before changing speakers."); return; }
        int id = ++connection;
        error = "";
        pendingConnect = complete;
        control.execute(() -> {
            try {
                CastRelay next = new CastRelay(selected.local, selected.peer, selected instanceof GoogleRenderer);
                main.post(() -> {
                    if (connection != id) { next.close(); return; }
                    boolean play = local.getPlayWhenReady();
                    long start = local.getCurrentPosition();
                    local.pause();
                    local.stop();
                    device = selected;
                    relay = next;
                    wanted = play;
                    selection++;
                    anchor(start);
                    attachCastVolume(selected);
                    if (local.getCurrentMediaItem() == null) finishConnect("");
                    else load(local.getCurrentMediaItem(), start);
                    updatePower();
                    invalidateState();
                });
            } catch (IOException e) {
                main.post(() -> { if (connection == id) finishConnect("This Wi-Fi route is no longer available."); });
            }
        });
    }
    private void finishConnect(String problem) {
        Consumer<String> cb = pendingConnect;
        pendingConnect = null;
        if (cb != null) cb.accept(problem);
    }

    /** Release the media tokens immediately. A renderer taken over by another controller is left alone. */
    void disconnect(boolean stop, String problem) {
        connection++;
        selection++;
        intent++;
        NetworkRenderer old = device;
        String oldMedia = lastOwned;
        long resumeAt = currentPosition();
        device = null;
        detachCastVolume();
        item = null;
        media = lastOwned = "";
        if (relay != null) relay.close();
        relay = null;
        if (old != null) control.execute(() -> {
            try {
                if (stop && !oldMedia.isEmpty() && oldMedia.equals(old.read().uri)) old.stop();
            } catch (IOException ignored) { /* The receiver may already have left Wi-Fi. */ }
            finally { old.leave(); }
        });
        working = wanted = ended = sawPlay = polling = awaitingPlay = false;
        duration = 0;
        updatePower();
        main.removeCallbacks(poll);
        if (old != null && local.getCurrentMediaItem() != null) local.seekTo(resumeAt);
        error = problem;
        finishConnect(problem.isEmpty() ? "Cast connection canceled." : problem);
        invalidateState();
    }

    private void syncTrack() {
        MediaItem next = local.getCurrentMediaItem();
        if (next == null) {
            if (item != null) disconnect(true, "");
        } else if (item == null || next.localConfiguration.tag != item.localConfiguration.tag) {
            load(next, local.getCurrentPosition());
        }
    }

    private void load(MediaItem next, long start) {
        int rev = ++selection;
        intent++;
        item = next;
        Long known = next.mediaMetadata.durationMs;
        duration = known != null && known > 0 ? known : 0;
        if (duration == 0 && next.localConfiguration.tag instanceof org.json.JSONObject legacy)
            duration = (long) (legacy.optDouble("duration", 0) * 1000);
        working = true;
        updatePower();
        ended = sawPlay = polling = awaitingPlay = false;
        media = error = "";
        failures = 0;
        anchor(start);
        main.removeCallbacks(poll);
        NetworkRenderer target = device;
        CastRelay publisher = relay;
        publisher.revoke();
        CastRelay.Source source = sources.forItem(next);
        String title = string(next.mediaMetadata.title), artist = string(next.mediaMetadata.artist), album = string(next.mediaMetadata.albumTitle);
        control.execute(() -> {
            if (rev != selection) return;
            try {
                CastRelay.Publication key = publisher.publish(source);
                if (rev != selection) return;
                String url = publisher.url(key);
                target.load(url, key.mime, title, artist, album);
                if (rev != selection) {
                    try { if (url.equals(target.read().uri)) target.stop(); } catch (IOException ignored) { }
                    return;
                }
                main.post(() -> {
                    if (rev != selection) return;
                    media = lastOwned = url;
                    working = false;
                    updatePower();
                    long startAt = position;
                    anchor(startAt);
                    // A receiver loads paused at zero. Transfer a paused queue's
                    // position too, without sending Play or starting its clock.
                    if (wanted || startAt > 0) transport(wanted, startAt, wanted);
                    else { finishConnect(""); schedulePoll(); }
                    invalidateState();
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> { if (rev == selection) disconnect(true, "The renderer could not load this song. Check its supported audio formats and the Wi-Fi connection."); });
            }
        });
        invalidateState();
    }
    private static String string(CharSequence text) { return text == null ? "" : text.toString(); }
    private void schedulePoll() {
        main.removeCallbacks(poll);
        if (device != null && item != null) main.postDelayed(poll, awaitingPlay ? 450 : 1500);
    }

    private void transport(boolean play, long seek, boolean changePlay) {
        int rev = selection, command = ++intent;
        if (changePlay) {
            awaitingPlay = play;
            playDeadline = 0;
        }
        NetworkRenderer target = device;
        control.execute(() -> {
            if (rev != selection || target == null) return;
            try {
                if (changePlay) {
                    if (play) target.play();
                    else target.pause();
                }
                String warning = "";
                if (seek >= 0 && (seek > 0 || !changePlay)) {
                    try { target.seek(seek); }
                    catch (IOException unsupported) { warning = "This renderer could not seek to that position."; }
                }
                String message = warning;
                main.post(() -> {
                    if (rev != selection || command != intent) return;
                    error = message;
                    if (awaitingPlay) {
                        if (playDeadline == 0) playDeadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS;
                    } else finishConnect("");
                    schedulePoll();
                    invalidateState();
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> {
                    if (rev != selection || command != intent) return;
                    if (pendingConnect != null || awaitingPlay) disconnect(true, "The renderer could not start playback.");
                    else {
                        error = "The renderer could not complete this command.";
                        schedulePoll();
                        invalidateState();
                    }
                });
            }
        });
    }

    private void poll() {
        if (device == null || working || polling || media.isEmpty()) return;
        polling = true;
        int rev = selection, command = intent;
        NetworkRenderer target = device;
        control.execute(() -> {
            try {
                NetworkRenderer.Reading read = target.read();
                main.post(() -> {
                    if (rev != selection) return;
                    polling = false;
                    if (command == intent) accept(read);
                    schedulePoll();
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> {
                    if (rev != selection) return;
                    polling = false;
                    if (++failures >= 3) disconnect(false, "Lost the network speaker. Playback is paused on this phone.");
                    else schedulePoll();
                });
            }
        });
    }
    private void accept(NetworkRenderer.Reading reading) {
        failures = 0;
        if (!reading.uri.isEmpty() && !reading.uri.equals("NOT_IMPLEMENTED") && !media.equals(reading.uri)) {
            disconnect(false, "Another source is using this renderer.");
            return;
        }
        if ("ERROR_OCCURRED".equals(reading.state)) {
            disconnect(true, START_FAILED);
            return;
        }
        if (reading.duration > 0) duration = reading.duration;
        if (awaitingPlay) {
            if (!"PLAYING".equals(reading.state)) {
                if (playDeadline != 0 && SystemClock.elapsedRealtime() >= playDeadline)
                    disconnect(true, START_FAILED);
                return;
            }
            anchor(reading.position >= 0 ? reading.position : position);
            awaitingPlay = false;
            // A rejected seek is a warning on a working connection. The picker
            // releases the session for any non-empty connection failure.
            finishConnect("");
        }
        long previous = currentPosition();
        if (!ended && wanted && ("FINISHED".equals(reading.state) || "STOPPED".equals(reading.state) && sawPlay)) {
            sawPlay = false;
            if ("FINISHED".equals(reading.state) || duration <= 0 || previous >= duration - 3500) {
                int i = local.getCurrentMediaItemIndex();
                int next = local.getRepeatMode() == REPEAT_MODE_ONE ? i : local.getNextMediaItemIndex();
                if (!stopAtTrackEnd && next != C.INDEX_UNSET) {
                    if (remoteAdvance != null) remoteAdvance.accept(local.getMediaItemAt(next));
                    if (next == i) load(item, 0);
                    else { local.seekTo(next, 0); syncTrack(); }
                    return;
                }
                ended = true;
                // Match local ExoPlayer. Autoplay, late playlist pages and stations
                // need the original play intent. The sleep boundary explicitly pauses.
                wanted = !stopAtTrackEnd;
                anchor(duration > 0 ? duration : previous);
            } else { wanted = false; anchor(previous); }
        } else if ("PLAYING".equals(reading.state) || "PAUSED_PLAYBACK".equals(reading.state)) {
            wanted = "PLAYING".equals(reading.state);
            if (wanted) sawPlay = true;
            ended = false;
            // Some renderers reject or defer Seek until Play. A paused zero
            // before the first Play must not erase the pending resume point.
            // Explicit seeks (including a seek to zero) already update the anchor.
            boolean unstarted = !sawPlay && reading.position == 0 && previous > 0;
            anchor(!unstarted && reading.position >= 0 ? reading.position : previous);
        }
        updatePower();
        invalidateState();
    }

    private void attachCastVolume(NetworkRenderer selected) {
        castVolumeControl = selected instanceof DlnaRenderer sonos && sonos.hasPlaybackVolume()
                ? new DlnaVolumeControl(sonos, main, volumeIo) : selected.volumeControl();
        if (castVolumeControl == null) return;
        castVolumeControl.watchVolume(() -> {
            if (device == selected) reportCastVolume();
        });
        reportCastVolume();
    }

    private void detachCastVolume() {
        main.removeCallbacks(recheckCastVolume);
        waitingForCastVolume = false;
        if (castVolumeControl != null) castVolumeControl.watchVolume(null);
        castVolumeControl = null;
        castVolume = null;
    }

    private void reportCastVolume() {
        NetworkRenderer.Volume reported = castVolumeControl == null ? null : castVolumeControl.readVolume();
        if (waitingForCastVolume && reported != null && castVolume != null
                && (reported.percent() != castVolume.percent() || reported.muted() != castVolume.muted())) return;
        main.removeCallbacks(recheckCastVolume);
        waitingForCastVolume = false;
        if (!Objects.equals(castVolume, reported)) {
            castVolume = reported;
            invalidateState();
        }
    }

    private void expectCastVolume(NetworkRenderer.Volume requested) {
        // The SDK reports receiver volume asynchronously. Repeated keys build on the latest
        // requested level until the receiver confirms it or a delayed read reconciles it.
        castVolume = requested;
        waitingForCastVolume = true;
        main.removeCallbacks(recheckCastVolume);
        main.postDelayed(recheckCastVolume, 1000);
        reportCastVolume();
        invalidateState();
    }

    NetworkRenderer.Volume playbackCastVolume(Double requested) throws IOException {
        if (!waitingForCastVolume) reportCastVolume();
        if (requested != null) setCastVolume(requested);
        return castVolume;
    }

    private void setCastVolume(double requested) throws IOException {
        if (castVolumeControl == null || castVolume == null) return;
        if (!Double.isFinite(requested)) throw new IOException("Invalid speaker volume.");
        double level = Math.max(0, Math.min(1, requested));
        if (Math.abs(castVolume.level() - level) < 0.0001) return;
        NetworkRenderer.Volume next = new NetworkRenderer.Volume(level, castVolume.muted());
        castVolumeControl.setLevel(level);
        expectCastVolume(next);
    }

    private ListenableFuture<?> adjustCastVolume(double requested) {
        try {
            setCastVolume(requested);
            return Futures.immediateVoidFuture();
        } catch (IOException rejected) {
            recheckCastVolume.run();
            return Futures.immediateFailedFuture(rejected);
        }
    }

    @Override protected ListenableFuture<?> handleSetDeviceVolume(int volume, int flags) {
        return device == null ? super.handleSetDeviceVolume(volume, flags) : adjustCastVolume(volume / 100.0);
    }

    @Override protected ListenableFuture<?> handleIncreaseDeviceVolume(int flags) {
        if (device == null) return super.handleIncreaseDeviceVolume(flags);
        return castVolume == null ? Futures.immediateVoidFuture()
                : adjustCastVolume(castVolume.level() + CAST_VOLUME_STEP);
    }

    @Override protected ListenableFuture<?> handleDecreaseDeviceVolume(int flags) {
        if (device == null) return super.handleDecreaseDeviceVolume(flags);
        return castVolume == null ? Futures.immediateVoidFuture()
                : adjustCastVolume(castVolume.level() - CAST_VOLUME_STEP);
    }

    @Override protected ListenableFuture<?> handleSetDeviceMuted(boolean muted, int flags) {
        if (device == null) return super.handleSetDeviceMuted(muted, flags);
        if (castVolumeControl == null || castVolume == null || castVolume.muted() == muted)
            return Futures.immediateVoidFuture();
        try {
            NetworkRenderer.Volume next = new NetworkRenderer.Volume(castVolume.level(), muted);
            castVolumeControl.setMuted(muted);
            expectCastVolume(next);
            return Futures.immediateVoidFuture();
        } catch (IOException rejected) {
            recheckCastVolume.run();
            return Futures.immediateFailedFuture(rejected);
        }
    }

    @Override protected State getState() {
        State base = super.getState();
        if (local.getMediaItemCount() > 0 && !local.hasNextMediaItem() && hasQueueContinuation.getAsBoolean()) {
            base = base.buildUpon().setAvailableCommands(base.availableCommands.buildUpon()
                    .addAll(COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build()).build();
        }
        // Media3 reports an idle player to Android Auto as STATE_NONE, which disables the card.
        // Advertise the restored queue as paused and defer opening audio until playback is requested.
        if (device == null && waitingToPrepare && base.playbackState == STATE_IDLE && base.playerError == null
                && local.getMediaItemCount() > 0 && !base.playWhenReady)
            return base.buildUpon().setPlaybackState(STATE_READY).build();
        if (device == null) return base;
        Commands.Builder commands = base.availableCommands.buildUpon()
                .remove(COMMAND_SET_VOLUME).remove(COMMAND_SET_DEVICE_VOLUME)
                .remove(COMMAND_ADJUST_DEVICE_VOLUME).remove(COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)
                .remove(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
        if (castVolume != null) commands.addAll(COMMAND_GET_DEVICE_VOLUME, COMMAND_SET_DEVICE_VOLUME, COMMAND_ADJUST_DEVICE_VOLUME,
                COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
        State.Builder routed = base.buildUpon()
                .setDeviceInfo(castVolume == null ? REMOTE : ADJUSTABLE_REMOTE)
                .setDeviceVolume(castVolume == null ? 0 : castVolume.percent())
                .setIsDeviceMuted(castVolume != null && castVolume.muted());
        if (local.getMediaItemCount() == 0) return routed.setAvailableCommands(commands.build()).build();
        return routed.setAvailableCommands(commands.addAll(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_MEDIA_ITEM).build())
                .setPlayWhenReady(wanted, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(working || awaitingPlay ? STATE_BUFFERING : ended ? STATE_ENDED : STATE_READY)
                .setPlaybackSuppressionReason(PLAYBACK_SUPPRESSION_REASON_NONE)
                .setPlayerError(null)
                .setContentPositionMs(this::currentPosition)
                .setContentBufferedPositionMs(this::currentPosition)
                .setTotalBufferedDurationMs(PositionSupplier.ZERO)
                .build();
    }
    @Override protected ListenableFuture<?> handleSetPlayWhenReady(boolean play) {
        if (device == null) {
            if (play && waitingToPrepare) handlePrepare();
            error = "";
            return super.handleSetPlayWhenReady(play);
        }
        long p = currentPosition();
        wanted = play;
        updatePower();
        anchor(p);
        if (ended && play && item != null) load(item, 0);
        else if (!ended && !working && !media.isEmpty()) transport(play, play && !sawPlay ? p : -1, true);
        invalidateState();
        return Futures.immediateVoidFuture();
    }
    @Override protected ListenableFuture<?> handlePrepare() {
        waitingToPrepare = false;
        if (device == null) return super.handlePrepare();
        syncTrack();
        return Futures.immediateVoidFuture();
    }
    @Override protected ListenableFuture<?> handleStop() {
        waitingToPrepare = false;
        if (device == null) return super.handleStop();
        return handleSetPlayWhenReady(false);
    }
    @Override protected ListenableFuture<?> handleSeek(int index, long ms, int seekCommand) {
        // Media3 passes an unset index when a controller skips past the loaded timeline.
        if (index == C.INDEX_UNSET && (seekCommand == COMMAND_SEEK_TO_NEXT || seekCommand == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                && local.getMediaItemCount() > 0 && !local.isPlayingAd() && hasQueueContinuation.getAsBoolean()) {
            continueQueue.run();
            return Futures.immediateVoidFuture();
        }
        if (device == null) return super.handleSeek(index, ms, seekCommand);
        if (index < 0 || index >= local.getMediaItemCount()) return Futures.immediateVoidFuture();
        long start = ms == C.TIME_UNSET ? 0 : Math.max(0, ms);
        MediaItem next = local.getMediaItemAt(index);
        local.seekTo(index, start);
        if (ended || item == null || next.localConfiguration.tag != item.localConfiguration.tag) load(next, start);
        else {
            anchor(start);
            ended = false;
            if (!working && !media.isEmpty()) transport(wanted, start, false);
            invalidateState();
        }
        return Futures.immediateVoidFuture();
    }
    @Override protected ListenableFuture<?> handleRelease() {
        disconnect(true, "");
        control.shutdown();
        volumeIo.shutdown();
        return super.handleRelease();
    }
}
