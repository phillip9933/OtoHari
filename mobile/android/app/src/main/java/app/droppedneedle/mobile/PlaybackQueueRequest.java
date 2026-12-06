package app.droppedneedle.mobile;

import androidx.annotation.Nullable;
import com.getcapacitor.JSArray;
import org.json.JSONArray;
import org.json.JSONObject;

record PlaybackQueueRequest(String address, String token, @Nullable String userId, JSArray tracks,
                            int index, @Nullable String placement, @Nullable JSONObject profiles,
                            @Nullable JSONObject continuation, double positionSeconds, boolean playing,
                            @Nullable JSONArray ranks, @Nullable String savedRepeat, @Nullable JSONArray savedUpNext) {
    PlaybackQueueRequest(String address, String token, @Nullable String userId, JSArray tracks, int index,
                         @Nullable String placement, @Nullable JSONObject profiles) {
        this(address, token, userId, tracks, index, placement, profiles, null, 0, true, null, null, null);
    }

    PlaybackQueueRequest(String address, String token, @Nullable String userId, JSArray tracks, int index,
                         @Nullable String placement, @Nullable JSONObject profiles, @Nullable JSONObject continuation) {
        this(address, token, userId, tracks, index, placement, profiles, continuation, 0, true, null, null, null);
    }

    PlaybackQueueRequest(String address, String token, @Nullable String userId, JSArray tracks, int index,
                         @Nullable String placement, @Nullable JSONObject profiles, @Nullable JSONObject continuation,
                         double positionSeconds, boolean playing) {
        this(address, token, userId, tracks, index, placement, profiles, continuation, positionSeconds, playing,
                null, null, null);
    }
}
