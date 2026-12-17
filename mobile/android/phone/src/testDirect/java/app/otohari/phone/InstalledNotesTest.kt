package app.otohari.phone

import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class InstalledNotesTest {
    private val version = "2.0.0-private.4"
    private val tag = "android-v$version"
    private val day = 86_400_000L
    private var saved: String? = null
    private var status = 200
    private var payload = release("First")
    private var offline = false
    private var unknownLength = false
    private val requests = mutableListOf<Request>()

    private fun release(text: String) = JSONObject().put("tag_name", tag)
        .put("draft", false).put("body", text).toString()

    // Short-circuit every request before OkHttp can resolve a host or open a socket.
    private val http = installedNotesHttp.newBuilder().addInterceptor { chain ->
        requests.add(chain.request())
        if (offline) throw IOException()
        val data = payload.toResponseBody()
        val body = if (!unknownLength) data else object : ResponseBody() {
            override fun contentType() = data.contentType()
            override fun contentLength() = -1L
            override fun source() = data.source()
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(status).message("Fixture").body(body).build()
    }.build()

    private val source = InstalledNotesSource({ saved }, { saved = it }, http)

    @Test fun exactPublicEndpointAndNoIdentityOrRedirects() = runBlocking {
        for (bad in listOf("", "2.0", "2.0.0/other", "2.0.0?x", "2.0.0\n", "2.0.0-" + "x".repeat(75))) {
            assertEquals("", source.load(bad).text)
        }
        assertTrue(requests.isEmpty())
        assertEquals("First", source.load(version).text)
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://api.github.com/repos/phillip9933/OtoHari/releases/tags/$tag", request.url.toString())
        assertEquals(0, request.headers.size)
        assertSame(CookieJar.NO_COOKIES, http.cookieJar)
        assertSame(Authenticator.NONE, http.authenticator)
        assertSame(Authenticator.NONE, http.proxyAuthenticator)
        assertFalse(http.followRedirects)
        assertFalse(http.followSslRedirects)
        assertEquals(15_000, http.callTimeoutMillis)
    }

    @Test fun freshCacheThenOfflineFallbackAndRetryAreScopedToVersion() = runBlocking {
        source.load(version, day)
        offline = true
        assertEquals(InstalledNotesResult("First"), source.load(version, 2 * day - 1))
        assertEquals(1, requests.size)
        assertEquals(InstalledNotesResult("First", true), source.load(version, 2 * day))
        assertEquals(InstalledNotesResult(null, true), source.load("2.0.0", 2 * day))
        offline = false
        payload = release("Updated")
        assertEquals(InstalledNotesResult("Updated"), source.load(version, 2 * day))
        assertEquals(4, requests.size)
    }

    @Test fun missingReleaseCanBeRetriedAndNullBodyIsEmpty() = runBlocking {
        status = 404
        assertEquals(InstalledNotesResult(""), source.load(version))
        assertNull(saved)
        status = 200
        payload = """{"tag_name":"$tag","draft":false,"body":null}"""
        assertEquals(InstalledNotesResult(""), source.load(version))
        assertEquals(2, requests.size)
    }

    @Test fun rejectsMismatchesDraftsMalformedBodiesAndOversizedStreams() = runBlocking {
        for (invalid in listOf(
            "invalid",
            """{"tag_name":"android-v1.0.0","body":"Wrong"}""",
            """{"tag_name":"$tag","body":"Hidden","draft":true}""",
            """{"tag_name":"$tag","body":123}""",
            """{"tag_name":"$tag"}""",
            release("a".repeat(512 * 1024)),
        )) {
            payload = invalid
            assertEquals(InstalledNotesResult(null, true), source.load(version))
        }
        unknownLength = true
        assertEquals(InstalledNotesResult(null, true), source.load(version))
        status = 302
        payload = release("Redirect")
        assertEquals(InstalledNotesResult(null, true), source.load(version))
        assertNull(saved)
    }

    @Test fun plainBoundedTextSurvivesStorageFailures() = runBlocking {
        val broken = InstalledNotesSource({ error("Read failed") }, { error("Write failed") }, http)
        payload = release("  <b>Hello</b>\u0000\n\u202e![image](https://example.org)  ")
        assertEquals("<b>Hello</b>\n![image](https://example.org)", broken.load(version).text)
        saved = "bad cache"
        payload = release("a".repeat(7999) + "🎵")
        assertEquals("a".repeat(7999), source.load(version).text)
        assertEquals("a".repeat(7999), JSONObject(checkNotNull(saved)).getString("notes"))
    }
}
