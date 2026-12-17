package app.droppedneedle.mobile;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;
import com.google.android.gms.cast.CastDevice;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailabilityLight;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** A short foreground scan using the same receiver selector as the system Cast chooser. */
final class GoogleCastDiscovery {
    static final class Receiver {
        final String id, name, key;

        Receiver(MediaRouter.RouteInfo route, CastDevice device) {
            id = route.getId();
            name = route.getName();
            key = NetworkRenderer.visibilityKey("cast", device.getDeviceId());
        }
    }

    private final Activity activity;
    private final BiConsumer<List<Receiver>, String> complete;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaRouter.Callback activeScan = new MediaRouter.Callback() {};
    private final Runnable timeout = () -> finish(Collections.emptyList(), "Google Cast discovery timed out.");
    private final Runnable snapshot = this::snapshot;
    private MediaRouter router;
    private MediaRouteSelector selector;
    private boolean finished;

    GoogleCastDiscovery(Activity activity, BiConsumer<List<Receiver>, String> complete) {
        this.activity = activity;
        this.complete = complete;
    }

    static void withContext(Activity activity, Consumer<CastContext> ready, Consumer<String> failed) {
        int availability = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(activity);
        if (availability != ConnectionResult.SUCCESS) {
            String reason = availability == ConnectionResult.SERVICE_DISABLED ? "Google Play services is disabled."
                    : availability == ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED || availability == ConnectionResult.SERVICE_UPDATING
                    ? "Google Cast requires updated Google Play services."
                    : "Google Cast requires working Google Play services and Play Store.";
            failed.accept(reason);
            return;
        }
        CastContext.getSharedInstance(activity.getApplicationContext(), ForkJoinPool.commonPool())
                .addOnSuccessListener(ready::accept)
                .addOnFailureListener(error -> failed.accept("Google Cast is unavailable on this phone."));
    }

    static Receiver receiver(MediaRouter.RouteInfo route, MediaRouteSelector selector) {
        if (!route.isEnabled() || route.isDefault() || route.isBluetooth() || !route.matchesSelector(selector)) {
            return null;
        }
        CastDevice device = CastDevice.getFromBundle(route.getExtras());
        if (device == null || device.getDeviceId() == null || device.getDeviceId().isEmpty()) return null;
        return new Receiver(route, device);
    }

    void start() {
        main.postDelayed(timeout, 10000);
        try {
            withContext(activity, context -> {
                if (finished) return;
                if (activity.isFinishing() || activity.isDestroyed()) { cancel(); return; }
                try {
                    selector = context.getMergedSelector();
                    router = MediaRouter.getInstance(activity);
                    router.addCallback(selector, activeScan, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN);
                    main.postDelayed(snapshot, 3500);
                } catch (RuntimeException e) { unavailable(); }
            }, error -> finish(Collections.emptyList(), error));
        } catch (RuntimeException e) { unavailable(); }
    }

    private void snapshot() {
        try {
            Map<String, Receiver> receivers = new LinkedHashMap<>();
            for (MediaRouter.RouteInfo route : router.getRoutes()) {
                Receiver found = receiver(route, selector);
                if (found != null) receivers.putIfAbsent(found.key, found);
            }
            finish(new ArrayList<>(receivers.values()), "");
        } catch (RuntimeException e) { unavailable(); }
    }

    private void unavailable() {
        finish(Collections.emptyList(), "Google Cast discovery is unavailable.");
    }

    void cancel() {
        finish(Collections.emptyList(), "Cast search cancelled.");
    }

    private void finish(List<Receiver> receivers, String error) {
        if (finished) return;
        finished = true;
        main.removeCallbacks(timeout);
        main.removeCallbacks(snapshot);
        if (router != null) router.removeCallback(activeScan);
        complete.accept(receivers, error);
    }
}
