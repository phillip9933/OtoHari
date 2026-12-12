package app.droppedneedle.mobile;

import android.util.Base64;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

@CapacitorPlugin(name = "DNRead")
public class DNReadPlugin extends Plugin {
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).callTimeout(30, TimeUnit.SECONDS).build();
    private final ConcurrentHashMap<String, Call> active = new ConcurrentHashMap<>();

    @PluginMethod public void read(PluginCall bridge) {
        String id = bridge.getString("id"), kind = bridge.getString("kind", "");
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            String token = bridge.getString("token", "");
            HttpUrl base = HttpUrl.get(bridge.getString("server", ""));
            HttpUrl url = HttpUrl.get(bridge.getString("url", ""));
            boolean provider = kind.equals("provider-preview");
            String prefix = base.encodedPath().replaceFirst("/+$", "") + "/api/v3/";
            if (!token.matches("[!-~]*") || !base.username().isEmpty() || !base.password().isEmpty()
                || base.query() != null || base.fragment() != null || !url.username().isEmpty()
                || !url.password().isEmpty() || url.fragment() != null || (!provider && !url.encodedPath().startsWith(prefix))
                || !base.host().equals(url.host()) || base.port() != url.port() || !base.scheme().equals(url.scheme())
                || url.encodedPath().toLowerCase(Locale.ROOT).matches(".*%(2e|2f|5c).*")) throw new IllegalArgumentException();
            boolean json = kind.equals("json") || kind.equals("auth");
            String method = bridge.getString("method", "GET");
            String body = bridge.getString("body");
            String requestType = bridge.getString("contentType", "application/json");
            if ((provider && (!publicPreviewHost(url) || !token.isEmpty()))
                || (!json && ((!provider && token.isEmpty()) || !"GET".equals(method) || body != null))
                || !method.matches("GET|POST|PUT|PATCH|DELETE")
                || ("GET".equals(method) && body != null)
                || (!requestType.equals("application/json") && !(kind.equals("auth")
                    && "POST".equals(method)
                    && (url.encodedPath().equals(prefix + "auth/app-connect/token")
                        || url.encodedPath().equals(prefix + "auth/app-connect/device"))
                    && requestType.equals("application/x-www-form-urlencoded")))) throw new IllegalArgumentException();
            String accept;
            switch (kind) {
                case "artwork": accept = "image/*"; break;
                case "json":
                case "auth": accept = "application/json"; break;
                case "provider-preview":
                case "preview": accept = "audio/*, application/octet-stream"; break;
                default: throw new IllegalArgumentException();
            }
            Request.Builder request = new Request.Builder().url(url).header("Accept", accept);
            if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
            boolean requiresBody = method.equals("POST") || method.equals("PUT") || method.equals("PATCH");
            request.method(method, body != null || requiresBody
                ? RequestBody.create(body == null ? "" : body, body == null ? null : MediaType.get(requestType)) : null);
            if (kind.equals("preview")) request.header("Range", "bytes=0-2097151");
            Call call = HTTP.newCall(provider ? request.build() : CloudflareAccess.attach(getContext(), base, request.build()));
            if (active.putIfAbsent(id, call) != null) throw new IllegalArgumentException();
            call.enqueue(new Callback() {
                public void onFailure(Call ignored, IOException error) {
                    active.remove(id, call);
                    bridge.reject("Could not finish the DroppedNeedle request.");
                }
                public void onResponse(Call ignored, Response response) {
                    try (Response closed = response) {
                        String mime = response.header("Content-Type", "").split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                        boolean ok = response.isSuccessful();
                        JSObject result = new JSObject().put("status", response.code()).put("type", mime);
                        boolean jsonType = mime.matches("application/(json|[\\w.+-]+\\+json)");
                        boolean noBody = kind.equals("artwork") && response.code() == 202
                                || json && response.code() == 204;
                        boolean audio = provider || kind.equals("preview");
                        boolean validStatus = provider ? response.code() == 200 || response.code() == 206
                            : response.code() == (audio ? 206 : 200);
                        if (ok && !noBody && !json && (!validStatus
                            || (!audio && !mime.matches("image/(jpeg|png|webp|avif|gif)"))
                            || (audio && !(mime.startsWith("audio/") || mime.matches("application/(octet-stream|ogg|flac)")))))
                            throw new IOException();
                        if (!noBody && (ok && !json || jsonType)) {
                            boolean text = !ok || json;
                            int limit = !ok ? 32768 : audio ? 2097152
                                    : kind.equals("auth") ? 262144 : 8388608;
                            if (response.body() == null || response.body().contentLength() > limit) throw new IOException();
                            byte[] bytes = readLimited(response.body().byteStream(), limit);
                            result.put("data", text ? new String(bytes, StandardCharsets.UTF_8) : Base64.encodeToString(bytes, Base64.NO_WRAP));
                        }
                        bridge.resolve(result);
                    } catch (IOException error) {
                        bridge.reject("The server returned an unsupported or oversized response.");
                    } finally {
                        active.remove(id, call);
                    }
                }
            });
        } catch (RuntimeException invalid) {
            bridge.reject("Invalid DroppedNeedle read.");
        }
    }

    private static boolean publicPreviewHost(HttpUrl url) {
        String host = url.host();
        return url.isHttps() && url.port() == 443
                && (host.endsWith(".dzcdn.net") || host.endsWith(".mzstatic.com") || host.equals("audio-ssl.itunes.apple.com"));
    }

    static byte[] readLimited(InputStream stream, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int n; (n = stream.read(buffer)) != -1;) {
            if (n > limit - output.size()) throw new IOException("Response exceeds its size limit.");
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }

    @PluginMethod public void cancel(PluginCall bridge) {
        Call call = active.get(bridge.getString("id", ""));
        if (call != null) call.cancel();
        bridge.resolve();
    }

    @Override protected void handleOnDestroy() {
        for (Call call : active.values()) call.cancel();
        super.handleOnDestroy();
    }
}
