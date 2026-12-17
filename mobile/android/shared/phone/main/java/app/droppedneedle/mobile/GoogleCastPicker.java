package app.droppedneedle.mobile;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import androidx.mediarouter.app.MediaRouteChooserDialog;
import androidx.mediarouter.media.MediaRouter;
import androidx.mediarouter.media.MediaRouteSelector;
import com.google.android.gms.cast.CastDevice;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import java.io.IOException;
import java.util.function.Consumer;

/** A session is handed to the player only after the user selects a Cast route. */
final class GoogleCastPicker implements SessionManagerListener<CastSession> {
    private final Activity activity;
    private final RoutedPlayer player;
    private final Consumer<String> complete;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int generation;
    private final Runnable timeout = () -> finish("The Cast device did not respond.");
    private MediaRouteChooserDialog dialog;
    private SessionManager sessions;
    private GoogleRenderer connecting;
    private boolean finished;
    private String expectedKey;
    private CastSession selectedSession;
    private CastSession startingSession;

    private boolean matches(CastSession session) {
        CastDevice device = session == null ? null : session.getCastDevice();
        return device != null && device.getDeviceId() != null && !device.getDeviceId().isEmpty()
                && (expectedKey == null || expectedKey.equals(NetworkRenderer.visibilityKey("cast", device.getDeviceId())));
    }

    GoogleCastPicker(Activity activity, RoutedPlayer player, Consumer<String> complete) {
        this.activity = activity; this.player = player; this.complete = complete;
        generation = player.routeGeneration();
    }
    void show(String routeId, String key) {
        expectedKey = key;
        try {
            if (routeId != null) main.postDelayed(timeout, 35000);
            GoogleCastDiscovery.withContext(activity, context -> {
                if (finished) return;
                if (activity.isFinishing() || activity.isDestroyed()) { cancel(); return; }
                try {
                    sessions = context.getSessionManager();
                    sessions.addSessionManagerListener(this, CastSession.class);
                    if (routeId != null) {
                        selectRoute(context.getMergedSelector(), routeId);
                        return;
                    }
                    dialog = new MediaRouteChooserDialog(activity);
                    dialog.setRouteSelector(context.getMergedSelector());
                    dialog.setOnCancelListener(d -> finish(""));
                    dialog.setOnDismissListener(d -> {
                        if (!finished) { main.removeCallbacks(timeout); main.postDelayed(timeout, 35000); }
                    });
                    dialog.show();
                } catch (RuntimeException e) {
                    android.util.Log.w("DNCast", "Device chooser unavailable: " + e.getClass().getSimpleName());
                    finish("The Google Cast connection could not open.");
                }
            }, this::finish);
        } catch (RuntimeException e) { unavailable(); }
    }
    private void selectRoute(MediaRouteSelector selector, String routeId) {
        // Selecting an already selected route doesn't emit another session-start event.
        CastSession current = sessions.getCurrentCastSession();
        if (current != null && current.isConnected() && matches(current)) {
            onSessionStarted(current, "");
            return;
        }
        MediaRouter router = MediaRouter.getInstance(activity);
        MediaRouter.RouteInfo selected = null;
        for (MediaRouter.RouteInfo route : router.getRoutes()) {
            GoogleCastDiscovery.Receiver receiver = GoogleCastDiscovery.receiver(route, selector);
            // Route IDs can change between the discovery snapshot and the tap.
            // Never substitute by friendly name or route ID alone.
            if (receiver == null || !receiver.key.equals(expectedKey)) continue;
            selected = route;
            if (routeId.equals(route.getId())) break;
        }
        if (selected == null) {
            finish("This Cast device is no longer available. Refresh the speaker list.");
            return;
        }
        if (selected.isSelected()) {
            if (current != null && (current.isConnecting() || current.isResuming())) return;
            if (sessions.getCurrentSession() != null) {
                finish("The Cast session is changing. Wait a moment and select the speaker again.");
                return;
            }
            // A stale MediaRouter selection with no framework session needs a new selection event.
            router.unselect(MediaRouter.UNSELECT_REASON_DISCONNECTED);
        }
        selected.select();
    }

    void cancel() { finish(""); }
    private void unavailable() {
        finish("Google Cast is unavailable on this phone.");
    }
    private void finish(String error) {
        if (finished) return;
        finished = true;
        main.removeCallbacks(timeout);
        if (sessions != null) sessions.removeSessionManagerListener(this, CastSession.class);
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        GoogleRenderer pending = connecting;
        if (pending != null) {
            if (player.routeGeneration() == generation + 1) player.disconnect(true, "");
            pending.leave();
        }
        complete.accept(error);
    }
    @Override public void onSessionStarting(CastSession session) {
        if (finished || selectedSession != null) return;
        startingSession = session;
        main.postDelayed(timeout, 35000);
    }

    private void reject(CastSession session, String message) {
        // Leave only an unclaimed session started during this selection. A late
        // callback must never end a newer route or a pre-existing resumed session.
        boolean leave = session == startingSession && sessions.getCurrentCastSession() == session;
        finish(message);
        if (leave && sessions.getCurrentCastSession() == session) sessions.endCurrentSession(false);
    }
    @Override public void onSessionStarted(CastSession session, String id) {
        if (finished || selectedSession == session) return;
        if (sessions.getCurrentCastSession() != session || !matches(session)) {
            reject(session, "The Cast selection changed. Select the device again.");
            return;
        }
        if (generation != player.routeGeneration()) {
            reject(session, "Playback changed while choosing the Cast device.");
            return;
        }
        try {
            selectedSession = session;
            GoogleRenderer selected = GoogleRenderer.selected(activity, sessions, session);
            connecting = selected;
            player.connect(selected, error -> {
                connecting = null;
                if (!error.isEmpty()) selected.leave();
                finish(error);
            });
        } catch (IOException | RuntimeException e) {
            reject(session, "This Cast device needs a reachable IPv4 address on the phone’s Wi-Fi network.");
        }
    }
    @Override public void onSessionStartFailed(CastSession session, int reason) { finish("Could not connect to the Cast device."); }
    @Override public void onSessionResumed(CastSession session, boolean suspended) { onSessionStarted(session, ""); }
    @Override public void onSessionResumeFailed(CastSession session, int reason) { onSessionStartFailed(session, reason); }
    @Override public void onSessionEnded(CastSession session, int reason) {
        if (selectedSession == session) finish("The Cast session ended before playback started.");
    }
    @Override public void onSessionEnding(CastSession session) {}
    @Override public void onSessionSuspended(CastSession session, int reason) {}
    @Override public void onSessionResuming(CastSession session, String id) {}
}
