package app.droppedneedle.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.Nullable;
import com.getcapacitor.JSArray;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONException;

/** Owns the current autoplay preference and the lifetime of a similar-music request. */
final class PlaybackAutoplay {
    interface Apply { void append(JSArray tracks) throws JSONException; }

    private final SharedPreferences preferences;
    private final Consumer<Runnable> post;
    private boolean enabled;
    private SimilarMusic pending;
    private String problem;

    PlaybackAutoplay(Context context, Consumer<Runnable> post) {
        preferences = context.getSharedPreferences("dn-autoplay", Context.MODE_PRIVATE);
        this.post = post;
    }

    boolean enabled() { return enabled; }
    boolean waiting() { return pending != null; }
    @Nullable String problem() { return problem; }

    void attach(PlaybackAccess owner) {
        enabled = preferences.getBoolean(key(owner.base, owner.userId), false);
    }

    void detach() { enabled = false; }

    boolean setting(String server, String user, @Nullable Boolean value, @Nullable PlaybackAccess owner,
                    Runnable changed) {
        HttpUrl url = HttpUrl.parse(server);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty()
                || url.query() != null || url.fragment() != null)
            throw new IllegalArgumentException("Invalid DroppedNeedle server.");
        String key = key(url, user);
        if (value != null) {
            preferences.edit().putBoolean(key, value).apply();
            if (owner != null && owner.base.equals(url) && Objects.equals(owner.userId, user)) {
                enabled = value;
                if (!enabled) cancel();
                changed.run();
            }
        }
        return preferences.getBoolean(key, false);
    }

    private static String key(HttpUrl url, String user) {
        return new JSONArray(Arrays.asList(url.toString(), user)).toString();
    }

    void cancel() {
        if (pending != null) pending.cancel();
        pending = null;
        problem = null;
    }

    void unavailable() {
        cancel();
        problem = "Go online to continue with similar music.";
    }

    void start(OkHttpClient client, PlaybackAccess owner, JSArray tracks, JSONArray heard,
               BooleanSupplier current, Apply apply) {
        SimilarMusic request = new SimilarMusic(client, owner);
        pending = request;
        problem = null;
        client.dispatcher().executorService().execute(() -> {
            try {
                JSArray additions = request.plan(tracks, heard);
                post.accept(() -> {
                    if (!finish(request) || !current.getAsBoolean()) return;
                    try { apply.append(additions); }
                    catch (JSONException | IllegalArgumentException failure) {
                        problem = "Could not add similar tracks to the queue.";
                    }
                });
            } catch (IOException | JSONException | IllegalArgumentException failure) {
                post.accept(() -> {
                    if (!finish(request)) return;
                    // Network errors can include the server address. Only show DN radio status.
                    String message = failure.getMessage();
                    problem = message != null && (message.startsWith("DroppedNeedle ") || message.startsWith("This queue "))
                            ? message : "Could not load similar music from DroppedNeedle.";
                });
            }
        });
    }

    private boolean finish(SimilarMusic request) {
        if (pending != request) return false;
        pending = null;
        return true;
    }
}
