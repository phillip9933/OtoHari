package app.droppedneedle.mobile;

import android.content.Context;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;

/** Validate a bridge request before changing the live queue, its owner or a pending restore. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
record PlaybackQueuePlan(PlaybackAccess owner, ArrayList<MediaItem> items, int index, long positionMs,
                         int repeat, @Nullable LibraryWindow window, boolean append) {

    static PlaybackQueuePlan prepare(Context context, PlaybackQueueRequest request,
                                     @Nullable PlaybackAccess active, boolean hasTracks, int repeat)
            throws JSONException {
        double millis = request.positionSeconds() * 1000;
        if (!Double.isFinite(millis) || millis < 0 || millis >= Long.MAX_VALUE)
            throw new IllegalArgumentException("Invalid playback position.");
        int index = request.index();
        if (request.tracks() == null || index < 0 || index >= request.tracks().length())
            throw new IllegalArgumentException("Choose a track to play.");
        String placement = request.placement();
        if (placement != null && !"next".equals(placement) && !"upNext".equals(placement) && !"end".equals(placement))
            throw new IllegalArgumentException("Unknown queue placement.");
        if (placement != null && request.continuation() != null)
            throw new IllegalArgumentException("Invalid initial library queue.");
        if (request.savedRepeat() != null) {
            if (placement != null || request.continuation() != null && !request.continuation().has("smartSnapshot"))
                throw new IllegalArgumentException("Invalid saved queue.");
            repeat = switch (request.savedRepeat()) {
                case "off" -> Player.REPEAT_MODE_OFF;
                case "one" -> Player.REPEAT_MODE_ONE;
                case "all" -> Player.REPEAT_MODE_ALL;
                default -> throw new IllegalArgumentException("Invalid repeat mode.");
            };
        }
        int count = request.tracks().length();
        if (request.ranks() != null && (request.savedRepeat() == null || request.ranks().length() != count
                || !uniqueIndices(request.ranks(), 0, count)))
            throw new IllegalArgumentException("Invalid saved shuffle order.");
        if (request.savedUpNext() != null && (placement != null || !uniqueIndices(request.savedUpNext(), index + 1, count)))
            throw new IllegalArgumentException("Invalid saved Up Next entries.");

        LibraryWindow window = LibraryWindow.parse(request.continuation(), count);
        boolean append = placement != null && hasTracks;
        PlaybackAccess next = new PlaybackAccess(context, request.address(), request.token(), request.userId());
        if (append && !next.sameSession(active))
            throw new IllegalArgumentException("This queue belongs to a different session.");
        PlaybackAccess owner = append ? active : next;
        ArrayList<MediaItem> items = PlaybackQueueItems.items(owner, request.tracks());
        if (window != null && window.smartSnapshot != null) PlaybackQueueItems.assignSmartIndices(window, items);
        owner.profiles.migrate(request.profiles());
        return new PlaybackQueuePlan(owner, items, index, (long) millis, repeat, window, append);
    }

    // optInt would silently coerce fractional ranks, oversized integers and numeric strings.
    static boolean uniqueIndices(JSONArray values, int first, int count) {
        if (values.length() > count - first) return false;
        boolean[] seen = new boolean[count];
        for (int i = 0; i < values.length(); i++) {
            Object raw = values.opt(i);
            if (!(raw instanceof Number number)) return false;
            int value = number.intValue();
            if (value != number.doubleValue() || value < first || value >= count || seen[value]) return false;
            seen[value] = true;
        }
        return true;
    }
}
