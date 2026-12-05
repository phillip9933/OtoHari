package app.droppedneedle.mobile;

import static app.droppedneedle.mobile.PlaybackQueueItems.trackIdentity;

import android.content.Context;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Captures the queue in the existing SavedQueue format and validates it before playback is changed. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackQueueArchive {
    private final Player player;
    private final QueueOrder order;
    private final SavedQueue disk;
    private SecretKey key;
    private String revision;
    // The UI also needs a version for queues that have no storage key.
    private String version = UUID.randomUUID().toString();
    private JSONObject previous;
    private JSONArray heard = new JSONArray();

    PlaybackQueueArchive(Player player, QueueOrder order, SavedQueue disk) {
        this.player = player;
        this.order = order;
        this.disk = disk;
    }

    void invalidate() { version = UUID.randomUUID().toString(); }
    String version() { return version; }

    @Nullable JSONObject previous() { return previous; }
    void previous(@Nullable JSONObject record) { previous = record; }
    JSONArray heard() { return heard; }
    void clearHistory() { heard = new JSONArray(); }

    void attach(PlaybackAccess owner) {
        revision = null;
        key = SavedQueue.key(owner.base.toString(), owner.token);
    }

    void detach() { key = null; }

    void clear() {
        detach();
        revision = null;
        previous = null;
        clearHistory();
    }

    void restored(Restore restored) {
        heard = restored.heard();
        previous = restored.previous();
        revision = restored.revision();
    }

    void save(@Nullable PlaybackAccess owner, LibraryQueuePager pager, int repeat, boolean playing,
              boolean changingWindow, boolean includeTracks) {
        if (includeTracks) invalidate();
        if (changingWindow || key == null || player.getMediaItemCount() == 0) return;
        if (includeTracks) revision = UUID.randomUUID().toString();
        if (revision == null) return;
        JSObject state = capture(owner, pager, repeat, playing, includeTracks);
        if (includeTracks && previous != null) state.put("previousQueue", previous);
        disk.write(key, state, includeTracks);
    }

    JSObject capture(@Nullable PlaybackAccess access, LibraryQueuePager pager, int repeat,
                     boolean playing, boolean includeTracks) {
        JSObject state = new JSObject();
        state.put("revision", revision == null ? UUID.randomUUID().toString() : revision);
        if (access != null && access.userId != null) state.put("userId", access.userId);
        state.put("index", player.getCurrentMediaItemIndex());
        state.put("position", Math.max(0, player.getCurrentPosition()));
        state.put("repeat", repeat);
        if (order.consume(player)) invalidate();
        state.put("upNext", order.pending(player));
        if (pager.attached()) {
            state.put("continuation", pager.saved(includeTracks));
            state.put("libraryExtras", order.extraIndices(player));
        }
        if (includeTracks) {
            state.put("tracks", PlaybackQueueItems.tracks(player, order, false));
            if (order.shuffled()) state.put("shuffleOrder", order.save(player));
            if (heard.length() > 0) state.put("heard", heard);
        }
        state.put("playing", playing);
        return state;
    }

    void rememberPruned(int count) throws JSONException {
        if (count <= 0)
            return;
        // Keep a compact recent history even after the mobile queue window discards full track metadata.
        JSONArray recent = new JSONArray();
        for (int i = Math.max(0, heard.length() + count - 500); i < heard.length(); i++) recent.put(heard.get(i));
        for (int i = Math.max(0, count - 500); i < count; i++) {
            JSONObject song = (JSONObject) trackIdentity(player.getMediaItemAt(i));
            recent.put(new JSONObject()
                    .put("id", song.getString("id"))
                    .put("recordingMbid", song.opt("recordingMbid")));
        }
        heard = recent;
    }

    record Restore(ArrayList<MediaItem> tracks, int index, long position, int repeat,
                   String revision, LibraryWindow window, JSONArray extras,
                   JSONArray shuffleOrder, JSONArray upNext, JSONArray heard,
                   JSONObject previous, boolean playing) {}

    static Restore validate(Context context, PlaybackAccess next, JSONObject record, boolean headset) throws JSONException {
        if (record.has("userId") && !Objects.equals(next.userId, record.optString("userId")))
            throw new JSONException("Invalid saved queue owner.");
        JSArray queue = new JSArray(record.getJSONArray("tracks").toString());
        int index = record.getInt("index"), repeat = record.getInt("repeat");
        long position = Math.max(0, record.getLong("position"));
        String savedRevision = record.getString("revision");
        if (index < 0 || index >= queue.length() || repeat < Player.REPEAT_MODE_OFF || repeat > Player.REPEAT_MODE_ALL)
            throw new JSONException("Invalid saved cursor");
        ArrayList<MediaItem> checked = PlaybackQueueItems.items(next, queue);
        LibraryWindow window;
        JSONArray extras = record.optJSONArray("libraryExtras");
        try { window = LibraryWindow.parse(record.optJSONObject("continuation"),
                checked.size() - (extras == null ? 0 : extras.length())); }
        catch (JSONException badCursor) { window = null; }
        if (headset && (next.offline == null ||
                (next.offline.offlineOnly() || StreamProfiles.active(context) == StreamProfiles.Path.OFFLINE)
                        && !next.offline.hasSavedAudio(checked.get(index).localConfiguration.uri.toString())))
            throw new IllegalArgumentException("The current song is unavailable offline.");
        JSONArray savedHeard = record.optJSONArray("heard");
        return new Restore(checked, index, position, repeat, savedRevision, window, extras,
                record.optJSONArray("shuffleOrder"), record.optJSONArray("upNext"),
                savedHeard == null ? new JSONArray() : savedHeard, record.optJSONObject("previousQueue"),
                record.optBoolean("playing"));
    }
}
