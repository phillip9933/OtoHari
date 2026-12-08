package app.droppedneedle.mobile;

import android.content.Context;
import androidx.annotation.Nullable;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Adds a device-local Access service token to HTTPS requests to a configured DN API. */
final class CloudflareAccess {
    private static final String KEY_PREFIX = "capacitor-storage_dn.mobile.cloudflare.";
    private static final Pattern ENCODED_SEPARATOR = Pattern.compile("%(2e|2f|5c)", Pattern.CASE_INSENSITIVE);

    private CloudflareAccess() {}

    // Use only with clients that reject both HTTP and HTTPS redirects. The receiver, external
    // previews and the sign-in browser never receive these headers.
    static Request attach(@Nullable Context context, @Nullable HttpUrl base, Request request) {
        if (context == null || !permits(base, request.url())) return request;
        return addHeaders(request, HeadsetAccount.encryptedValue(context, storageKey(base)));
    }

    static Call.Factory calls(Call.Factory client, @Nullable Context context, @Nullable HttpUrl base) {
        return request -> client.newCall(attach(context, base, request));
    }

    static String storageKey(HttpUrl base) {
        return KEY_PREFIX + base.toString().replaceFirst("/+$", "");
    }

    static boolean permits(@Nullable HttpUrl base, HttpUrl url) {
        return base != null && base.isHttps() && url.isHttps() && base.host().equals(url.host())
                && base.port() == url.port() && base.username().isEmpty() && base.password().isEmpty()
                && base.query() == null && base.fragment() == null
                && url.username().isEmpty() && url.password().isEmpty() && url.fragment() == null
                && url.encodedPath().startsWith(base.encodedPath().replaceFirst("/+$", "") + "/api/v3/")
                && !ENCODED_SEPARATOR.matcher(url.encodedPath()).find();
    }

    static Request addHeaders(Request request, @Nullable String encoded) {
        if (encoded == null) return request;
        try {
            Object wrapped = new JSONTokener(encoded).nextValue();
            if (!(wrapped instanceof String text)) return request;
            JSONObject stored = new JSONObject(text);
            Object id = stored.opt("clientId"), secret = stored.opt("clientSecret");
            if (!(id instanceof String clientId) || !(secret instanceof String clientSecret)
                    || !clientId.matches("[!-~]{1,256}") || !clientSecret.matches("[!-~]{1,512}")) return request;
            return request.newBuilder().header("CF-Access-Client-Id", clientId)
                    .header("CF-Access-Client-Secret", clientSecret).build();
        } catch (JSONException invalid) {
            return request;
        }
    }
}
