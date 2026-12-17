package app.droppedneedle.mobile;

import android.os.Handler;
import java.io.IOException;
import java.util.concurrent.Executor;

/** Keeps blocking Sonos requests off both the player thread and the transport queue. */
final class DlnaVolumeControl implements NetworkRenderer.VolumeControl {
    private final DlnaRenderer speaker;
    private final Handler main;
    private final Executor io;
    private final Runnable poll = this::update;
    private volatile boolean attached;
    private Runnable changed;
    private NetworkRenderer.Volume confirmed, displayed;
    private Integer pendingLevel;
    private Boolean pendingMute;
    private boolean busy;

    DlnaVolumeControl(DlnaRenderer speaker, Handler main, Executor io) {
        this.speaker = speaker;
        this.main = main;
        this.io = io;
    }

    @Override public NetworkRenderer.Volume readVolume() { return displayed; }

    @Override public void setLevel(double level) {
        if (!attached || displayed == null) return;
        pendingLevel = (int) Math.round(level * 100);
        displayed = new NetworkRenderer.Volume(pendingLevel / 100.0, displayed.muted());
        update();
    }

    @Override public void setMuted(boolean muted) {
        if (!attached || displayed == null) return;
        pendingMute = muted;
        displayed = new NetworkRenderer.Volume(displayed.level(), muted);
        update();
    }

    @Override public void watchVolume(Runnable listener) {
        changed = listener;
        attached = listener != null;
        main.removeCallbacks(poll);
        if (attached) update();
    }

    private void update() {
        if (!attached || busy) return;
        main.removeCallbacks(poll);
        busy = true;
        Integer level = pendingLevel;
        Boolean muted = pendingMute;
        pendingLevel = null;
        pendingMute = null;
        io.execute(() -> {
            if (!attached) return;
            try {
                if (level != null) speaker.setPlaybackVolume(level);
            } catch (IOException ignored) { /* Reconcile with the actual speaker level below. */ }
            if (!attached) return;
            try {
                if (muted != null) speaker.setPlaybackMuted(muted);
            } catch (IOException ignored) { /* Reconcile with the actual speaker mute state below. */ }
            if (!attached) return;
            NetworkRenderer.Volume reading = null;
            try { reading = speaker.readPlaybackVolume(); }
            catch (IOException ignored) { /* Keep the last confirmed state and retry on the next poll. */ }
            NetworkRenderer.Volume result = reading;
            main.post(() -> finish(result));
        });
    }

    private void finish(NetworkRenderer.Volume reading) {
        if (!attached) return;
        busy = false;
        if (reading != null) confirmed = reading;
        displayed = confirmed == null ? null : new NetworkRenderer.Volume(
                pendingLevel == null ? confirmed.level() : pendingLevel / 100.0,
                pendingMute == null ? confirmed.muted() : pendingMute);
        changed.run();
        if (pendingLevel != null || pendingMute != null) update();
        else main.postDelayed(poll, 2000);
    }
}
