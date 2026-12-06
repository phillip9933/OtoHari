package app.droppedneedle.mobile;

import static app.droppedneedle.mobile.PlaybackQueueItems.trackIdentity;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import com.getcapacitor.JSObject;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** Supplies a selected cast receiver with the current track and reports what it received. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackCastSource implements RoutedPlayer.Sources {
    private record Delivery(Object occurrence, AtomicReference<JSObject> status) {}

    private final Supplier<PlaybackAccess> access;
    private final OkHttpClient http;
    private Delivery delivery;

    PlaybackCastSource(Supplier<PlaybackAccess> access, OkHttpClient http) {
        this.access = access;
        this.http = http;
    }

    @Nullable JSObject delivery(@Nullable MediaItem item) {
        return delivery != null && delivery.occurrence() == trackIdentity(item) ? delivery.status().get() : null;
    }

    @Override public CastRelay.Source forItem(MediaItem item) {
        PlaybackAccess owner = access.get();
        AtomicReference<JSObject> observed = new AtomicReference<>();
        delivery = new Delivery(trackIdentity(item), observed);
        Uri canonical = item.localConfiguration.uri;
        String url = canonical.toString();
        StreamProfiles.Selection stream = owner == null ? null : owner.profiles.track();
        return (range, head) -> {
            PlaybackAccess current = access.get();
            if (owner == null || current == null || !owner.token.equals(current.token)
                    || !owner.base.equals(current.base) || !owner.permits(HttpUrl.parse(url), "stream/local/")) {
                throw new IOException("The playback session changed.");
            }
            if (owner.offline != null) {
                File file = owner.offline.playable(url);
                if (file != null) {
                    CastRelay.Media media = CastRelay.fromFile(file, CastRelay.audioType(file)).open(range, head);
                    if (!head && media.status >= 200 && media.status < 300) {
                        JSObject delivery = new JSObject();
                        delivery.put("source", owner.offline.playbackOrigin(url, file));
                        delivery.put("mime", media.mime);
                        observed.set(delivery);
                    }
                    return media;
                }
                if (owner.offline.offlineOnly()) throw new IOException("This song is not saved on this device.");
            }
            Uri selected = stream.forRequest(canonical);
            CastRelay.Media media = CastRelay.fromDn(http, selected.toString(), owner.token).open(range, head);
            if (media.status == 409 && ConversionSource.requested(selected)) {
                media.close();
                selected = ConversionSource.original(canonical);
                media = CastRelay.fromDn(http, selected.toString(), owner.token).open(range, head);
            }
            if (media.status >= 200 && media.status < 300) {
                stream.opened(selected);
                if (!head) {
                    JSObject delivery = StreamProfiles.networkDelivery(stream, selected, media.acceptRanges, false);
                    delivery.put("mime", media.mime);
                    observed.set(delivery);
                }
            }
            return media;
        };
    }
}
