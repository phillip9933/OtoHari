package app.droppedneedle.mobile;

import androidx.annotation.Nullable;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/** Fetch loudness for the current and upcoming songs independently of audio delivery. */
final class PlaybackLoudness {
    private static final int MAX_BYTES = 4096;
    private final LinkedHashMap<String, JSONObject> recent = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, Call> pending = new HashMap<>();
    private Set<String> selected = Collections.emptySet();

    @Nullable JSONObject get(String id) { return recent.get(id); }

    static Request request(HttpUrl base, String id, String token) {
        if (!OfflineStore.validTrackId(id)) throw new IllegalArgumentException("Invalid local track.");
        HttpUrl url = base.newBuilder().encodedPath(base.encodedPath().replaceAll("/+$", "") + "/api/v3/library/tracks")
                .addPathSegment(id).addPathSegment("loudness").query(null).fragment(null).build();
        return new Request.Builder().url(url).header("Authorization", "Bearer " + token).build();
    }

    // Selection and completion run on the player thread. Keep an in-flight lookup when the next song advances.
    void select(Set<String> ids, Function<String, Call> open, Consumer<Runnable> post, Runnable changed) {
        Set<String> previous = selected;
        selected = new HashSet<>(ids);
        pending.entrySet().removeIf(entry -> {
            if (selected.contains(entry.getKey())) return false;
            entry.getValue().cancel();
            return true;
        });
        for (String id : selected) {
            if (!previous.contains(id) && !recent.containsKey(id)) load(id, open.apply(id), post, changed);
        }
    }

    private void load(String id, Call call, Consumer<Runnable> post, Runnable changed) {
        pending.put(id, call);
        call.timeout().timeout(5, TimeUnit.SECONDS);
        call.enqueue(new Callback() {
            @Override public void onFailure(Call unused, IOException unavailable) {
                post.accept(() -> pending.remove(id, call));
            }
            @Override public void onResponse(Call unused, Response response) {
                JSONObject values = null;
                try (Response reply = response) {
                    ResponseBody body = reply.body();
                    if (reply.isSuccessful() && body != null && !body.source().request(MAX_BYTES + 1L))
                        values = decode(body.string());
                } catch (IOException | JSONException ignored) {
                    // Missing endpoints, proxy error pages and incomplete reads leave the track's existing tags in use.
                }
                JSONObject levels = values;
                post.accept(() -> {
                    if (!pending.remove(id, call)) return;
                    if (levels == null || levels.length() == 0) return;
                    recent.put(id, levels);
                    if (recent.size() > 128) recent.remove(recent.keySet().iterator().next());
                    changed.run();
                });
            }
        });
    }

    void reset() {
        pending.values().forEach(Call::cancel);
        pending.clear();
        selected = Collections.emptySet();
        recent.clear();
    }

    private static JSONObject decode(String text) throws JSONException {
        JSONObject response = new JSONObject(text), levels = new JSONObject();
        read(response, levels, "track_gain_db", "replayGainTrackDb", false);
        read(response, levels, "album_gain_db", "replayGainAlbumDb", false);
        read(response, levels, "track_peak", "replayGainTrackPeak", true);
        read(response, levels, "album_peak", "replayGainAlbumPeak", true);
        return levels;
    }
    private static void read(JSONObject response, JSONObject levels, String key, String tag, boolean peak) throws JSONException {
        Object value = response.opt(key);
        if (value instanceof Number number && Double.isFinite(number.doubleValue()) && (!peak || number.doubleValue() > 0))
            levels.put(tag, number.doubleValue());
    }
}
