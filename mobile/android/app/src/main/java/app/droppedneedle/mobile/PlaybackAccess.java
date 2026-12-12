package app.droppedneedle.mobile;

import android.content.Context;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.json.JSONObject;

/** Credentials, offline access and request policy for one playback session. */
final class PlaybackAccess implements OfflineDataSource.Library {
    final String artworkScope, artworkAuthority;
    final HttpUrl base;
    private final Context context;
    final String apiPath;
    final String token;
    final String userId;
    final OfflineStore offline;
    final StreamProfiles profiles;
    final ConcurrentHashMap<String, JSONObject> metadata = new ConcurrentHashMap<>();

    PlaybackAccess(Context context, String address, String token, @Nullable String userId) {
        this.context = context.getApplicationContext();
        offline = OfflineStore.forUser(context, address, userId);
        profiles = new StreamProfiles(context, address, userId, () -> StreamProfiles.active(context));
        base = HttpUrl.parse(address);
        if (base == null || !base.username().isEmpty()
                || !base.password().isEmpty() || base.query() != null || base.fragment() != null
                || token == null || token.isEmpty()) {
            throw new IllegalArgumentException("Connect to your DroppedNeedle server.");
        }
        this.token = token;
        this.userId = userId;
        artworkScope = CarArtworkProvider.scope(new HeadsetAccount(base, token, userId));
        artworkAuthority = context.getPackageName() + ".car-art";
        apiPath = base.encodedPath().replaceAll("/+$", "") + "/api/v3/";
    }

    @Override public OfflineStore store() { return offline; }
    @Override public JSONObject metadata(String id) { return metadata.get(id); }

    boolean allowsOnlineMedia() { return offline == null || !offline.offlineOnly(); }

    // Check before HttpUrl normalizes away dot segments. Query values are not path components.
    static boolean safeMediaPath(String raw) {
        if (raw == null || raw.indexOf('#') >= 0) return false;
        int query = raw.indexOf('?');
        String path = query < 0 ? raw : raw.substring(0, query);
        if (path.indexOf('\\') >= 0) return false;
        for (String part : path.split("/")) {
            if (!part.isEmpty() && !OfflineStore.validTrackId(android.net.Uri.decode(part))) return false;
        }
        return true;
    }

    boolean permits(HttpUrl url, String path) {
        return url != null && url.scheme().equals(base.scheme()) && url.host().equals(base.host())
                && url.port() == base.port() && url.username().isEmpty() && url.password().isEmpty()
                && url.fragment() == null && url.encodedPath().startsWith(apiPath + path)
                && safeMediaPath(url.encodedPath());
    }

    // The credential is part of playback ownership, including after a token rotation.
    boolean sameSession(@Nullable PlaybackAccess other) {
        return other != null && base.equals(other.base) && token.equals(other.token)
                && Objects.equals(userId, other.userId);
    }

    static OkHttpClient mediaClient(Supplier<PlaybackAccess> active) {
        return new OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false)
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    PlaybackAccess current = active.get();
                    String authorization = request.header("Authorization");
                    if (current == null || !current.permits(request.url(), "") ||
                            (authorization != null && !authorization.equals("Bearer " + current.token))) {
                        throw new IOException("Invalid DroppedNeedle media address.");
                    }
                    Request authorized = request.newBuilder()
                            .header("Authorization", "Bearer " + current.token).build();
                    return chain.proceed(CloudflareAccess.attach(current.context, current.base, authorized));
                }).addNetworkInterceptor(chain -> {
                    PlaybackAccess owner = chain.request().tag(PlaybackAccess.class);
                    if (owner != null && (owner != active.get() || !owner.allowsOnlineMedia()))
                        throw new IOException("Online media is unavailable.");
                    return chain.proceed(chain.request());
                }).build();
    }
}
