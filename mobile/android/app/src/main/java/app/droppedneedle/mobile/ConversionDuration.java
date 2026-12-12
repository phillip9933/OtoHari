package app.droppedneedle.mobile;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.extractor.FlacStreamMetadata;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Best-effort metadata for live conversions with no length in the queue. Runs on Media3's loader. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class ConversionDuration {
    private ConversionDuration() {}

    static long lookup(OkHttpClient http, PlaybackAccess owner, Uri stream) {
        String id = stream.getLastPathSegment();
        if (!owner.allowsOnlineMedia() || !OfflineStore.validTrackId(id)) return C.TIME_UNSET;
        JSONObject track = owner.metadata(id);
        if (track == null) return C.TIME_UNSET;
        String title = track.optString("title", "").trim();
        String album = track.optString("albumId", "");
        // Share a short budget across both requests. A slow metadata server must not block playback indefinitely.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        try {
            if ("flac".equalsIgnoreCase(track.optString("format"))) {
                long length = flacDuration(http, owner, id, deadline);
                if (length > 0) return length;
            }
            HttpUrl.Builder url = owner.base.newBuilder().encodedPath(owner.apiPath + "library/tracks")
                    .addQueryParameter("limit", "100");
            // Weekly Mix can supply a MusicBrainz release group as albumId.
            // Search by title first and require an exact local file ID below.
            if (!title.isEmpty()) url.addQueryParameter("q", title);
            else if (!album.isEmpty()) url.addQueryParameter("album_id", album);
            else return C.TIME_UNSET;
            Request request = new Request.Builder().tag(PlaybackAccess.class, owner).url(url.build()).build();
            try (Response response = execute(http, request, deadline)) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null || body.source().request(1024 * 1024 + 1L))
                    return C.TIME_UNSET;
                JSONArray items = new JSONObject(body.string()).getJSONArray("items");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject row = items.getJSONObject(i);
                    if (!id.equals(row.optString("id"))) continue;
                    double seconds = row.optDouble("duration_seconds", 0);
                    if (Double.isFinite(seconds) && seconds > 0) return Math.round(seconds * 1_000_000);
                }
            }
        } catch (IOException | JSONException unavailable) {
            // Playback still works without a timeline when the metadata server is unreachable.
        }
        return C.TIME_UNSET;
    }

    private static Response execute(OkHttpClient http, Request request, long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) throw new IOException("Lookup cancelled");
        Call call = http.newCall(request);
        call.timeout().timeout(remaining, TimeUnit.NANOSECONDS);
        return call.execute();
    }

    // A FLAC STREAMINFO block carries the exact sample count even if the catalog has no length.
    private static long flacDuration(OkHttpClient http, PlaybackAccess owner, String id, long deadline)
            throws IOException {
        HttpUrl original = owner.base.newBuilder().encodedPath(owner.apiPath + "stream/local/")
                .addPathSegment(id).addQueryParameter("format", "raw").build();
        Request request = new Request.Builder().tag(PlaybackAccess.class, owner).url(original)
                .header("Range", "bytes=0-41").build();
        try (Response response = execute(http, request, deadline)) {
            ResponseBody body = response.body();
            if (response.code() != 206 || body == null || !body.source().request(42)) return C.TIME_UNSET;
            byte[] data = body.source().readByteArray(42);
            if (data[0] != 'f' || data[1] != 'L' || data[2] != 'a' || data[3] != 'C'
                    || (data[4] & 127) != 0 || data[5] != 0 || data[6] != 0 || data[7] != 34)
                return C.TIME_UNSET;
            FlacStreamMetadata info = new FlacStreamMetadata(data, 8);
            return info.sampleRate > 0 ? info.getDurationUs() : C.TIME_UNSET;
        }
    }
}
