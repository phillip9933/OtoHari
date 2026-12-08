package app.droppedneedle.mobile;

import static org.junit.Assert.*;

import okhttp3.HttpUrl;
import okhttp3.Request;
import org.json.JSONObject;
import org.junit.Test;

public class CloudflareAccessTest {
    private static final HttpUrl BASE = HttpUrl.get("https://music.example/dn/");
    private static final String API = "https://music.example/dn/api/v3/";

    @Test public void onlyTargetsHttpsApiOnTheExactServerAndBasePath() {
        for (String path : new String[]{"auth/providers", "stream/local/123?download=1", "library/tracks"}) {
            assertTrue(path, CloudflareAccess.permits(BASE, HttpUrl.get(API + path)));
        }
        for (String target : new String[]{
                "http://music.example/dn/api/v3/tracks",
                "https://other.example/dn/api/v3/tracks",
                "https://music.example:444/dn/api/v3/tracks",
                "https://user@music.example/dn/api/v3/tracks",
                "https://music.example/dn/api/v3/tracks#anchor",
                "https://music.example/not-dn/api/v3/tracks",
                "https://music.example/dn/connect/device",
                "https://music.example/dn/api/v3/%2Ftracks"
        }) {
            assertFalse(target, CloudflareAccess.permits(BASE, HttpUrl.get(target)));
        }
        assertEquals("capacitor-storage_dn.mobile.cloudflare.https://music.example/dn",
                CloudflareAccess.storageKey(BASE));
    }

    @Test public void keepsDnAuthorizationAndRejectsMalformedStoredTokens() throws Exception {
        Request dn = new Request.Builder().url(API + "library/tracks")
                .header("Authorization", "Bearer dn-fixture").build();
        Request both = CloudflareAccess.addHeaders(dn,
                JSONObject.quote("{\"clientId\":\"fixture-id\",\"clientSecret\":\"fixture-secret\"}"));
        assertEquals("Bearer dn-fixture", both.header("Authorization"));
        assertEquals("fixture-id", both.header("CF-Access-Client-Id"));
        assertEquals("fixture-secret", both.header("CF-Access-Client-Secret"));
        assertSame(dn, CloudflareAccess.addHeaders(dn, null));
        for (String invalid : new String[]{
                "{}", "{\"clientId\":\"fixture-id\"}",
                "{\"clientId\":\"fixture-id\",\"clientSecret\":\"bad\\nvalue\"}"
        }) {
            assertSame(dn, CloudflareAccess.addHeaders(dn, JSONObject.quote(invalid)));
        }
    }
}
