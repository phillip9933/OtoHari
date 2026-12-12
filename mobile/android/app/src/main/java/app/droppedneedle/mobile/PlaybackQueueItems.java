package app.droppedneedle.mobile;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import com.getcapacitor.JSArray;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import okhttp3.HttpUrl;
import org.json.JSONException;
import org.json.JSONObject;

/** The media timeline uses track metadata objects to distinguish repeated occurrences. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackQueueItems {
    private PlaybackQueueItems() {}

    static ArrayList<MediaItem> items(PlaybackAccess access, JSArray queue) throws JSONException {
        ArrayList<MediaItem> items = new ArrayList<>();
        java.util.IdentityHashMap<JSONObject,Boolean> occurrences = new java.util.IdentityHashMap<>();
        for (int i = 0; i < queue.length(); i++) {
            JSONObject track = queue.getJSONObject(i);
            if (occurrences.put(track,true) != null || access.metadata.get(track.getString("id")) == track)
                track = new JSONObject(track.toString());
            String stream = track.getString("streamUrl");
            if (!PlaybackAccess.safeMediaPath(stream) || !access.permits(HttpUrl.parse(stream), "stream/local/")) {
                throw new IllegalArgumentException("Invalid DroppedNeedle stream.");
            }
            MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                    .setTitle(track.getString("title")).setArtist(track.getString("artist"))
                    .setAlbumTitle(track.getString("album"));
            metadata.setArtworkUri(CarArtworkProvider.uri(access.artworkAuthority, access.artworkScope, access.base, track));

            items.add(new MediaItem.Builder().setMediaId(track.getString("id"))
                    .setUri(stream).setTag(track).setMediaMetadata(metadata.build()).build());
        }
        return items;
    }

    static void remember(PlaybackAccess owner, ArrayList<MediaItem> items) {
        for (MediaItem item : items) owner.metadata.put(item.mediaId, (JSONObject) trackIdentity(item));
    }

    static Object trackIdentity(@Nullable MediaItem item) {
        return item == null || item.localConfiguration == null ? null : item.localConfiguration.tag;
    }

    static JSArray tracks(Player player, QueueOrder order, boolean libraryOnly) {
        JSArray tracks = new JSArray();
        for (int i = 0; i < player.getMediaItemCount(); i++) {
            if (libraryOnly && order.isExtra(player.getMediaItemAt(i))) continue;
            MediaItem item = player.getMediaItemAt(i);
            tracks.put(item.localConfiguration.tag);
        }
        return tracks;
    }

    static void assignSmartIndices(LibraryWindow window, ArrayList<MediaItem> tracks) throws JSONException {
        for (int index = 0; index < tracks.size(); index++) {
            int offset = window.loaded - tracks.size() + index;
            ((JSONObject) trackIdentity(tracks.get(index))).put("smartIndex", window.sourceIndex(offset));
        }
    }

    static int pruneForRadio(JSArray tracks, JSArray additions) throws JSONException {
        int bytes = additions.toString().getBytes(StandardCharsets.UTF_8).length;
        int trim = tracks.length();
        while (trim > 0 && tracks.length() - trim + additions.length() < 2000) {
            bytes += tracks.getJSONObject(trim - 1).toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > LibraryWindow.MAX_BYTES) break;
            trim--;
        }
        if (trim == tracks.length())
            throw new IllegalArgumentException("The next tracks exceed the mobile queue size limit.");
        return trim;
    }
}
