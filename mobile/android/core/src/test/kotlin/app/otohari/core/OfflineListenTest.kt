package app.otohari.core

import org.junit.Assert.*
import org.junit.Test
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

class OfflineListenTest {
    private val track = Track("one", "Track", "Artist", "Album", "a")
    private fun start(revision: Long = 4) = Listen(track.id, Listen.Offline(track, 123, revision)).also {
        assertNull(it.sample(0, 0, 100000, true))
    }

    @Test fun capturesOnlyOneCompletedOfflinePlayEvenAfterReconnect() {
        val listen = start()
        assertNull(listen.sample(5000, 5000, 100000, true))
        val event = listen.sample(99900, 0, 0, false, stop = true, ended = true)!!
        assertEquals(4L, event.offlineRevision)
        assertEquals(123L, event.body.getLong("timestamp"))
        assertEquals("Album", event.body.getString("album_name"))
        assertEquals("one", event.body.getString("track_id"))
        assertEquals(100000L, event.body.getLong("duration_ms"))
        assertNull(listen.sample(100010, 0, 0, false, stop = true, ended = true))
    }

    @Test fun retryUsesOnlyAudibleTimeAndKeepsTheOriginalOfflineRoute() {
        val listen = start()
        assertNull(listen.sample(40000, 40000, 0, false))
        assertNull(listen.sample(160000, 40000, 0, false))
        assertNull(listen.sample(180000, 40000, 0, true))
        val stop = requireNotNull(listen.sample(240000, 0, 0, false, stop = true, ended = true))
        assertEquals(123L, stop.body.getLong("timestamp"))
        assertEquals(4L, stop.offlineRevision)
        assertNull(listen.sample(240001, 0, 0, false, stop = true, ended = true))

        val skipped = start()
        assertNull(skipped.sample(5000, 99000, 0, false))
        assertNull(skipped.sample(120000, 99000, 0, true))
        assertNull(skipped.sample(121000, 0, 0, false, stop = true, ended = true))
    }

    @Test fun disabledSeekSkippedAndRewoundPlaysStaySilent() {
        assertNull(start(1).sample(100000, 100000, 0, false, stop = true))
        assertNull(start().sample(5000, 99000, 0, false, stop = true))
        assertNull(start().sample(85000, 85000, 0, false, stop = true))
        assertNull(start().sample(100000, 40000, 0, false, stop = true))
    }
}

class OfflineSubmitTest {
    @Test fun eachAttemptSendsTheCurrentClockAndPreservesTheStoredStart() {
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("music.example").build()
        val queued = """{"timestamp":1000,"track_id":"song","track_name":"Long ago","duration_ms":180123}"""
        val attempts = mutableListOf<org.json.JSONObject>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            attempts.add(org.json.JSONObject(buffer.readUtf8()))
            val result = if (attempts.size == 1) """{"accepted":false,"services":{}}""" else """{"accepted":true}"""
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("fixture").body(result.toResponseBody("application/json".toMediaType())).build()
        }.build()
        fun send(at: Long) = app.droppedneedle.mobile.retryOffline(http, url, "fixture", queued, at) { true }
        assertTrue(send(1_300_458))
        assertFalse(send(1_500_123))
        assertEquals(listOf(1_300_458L, 1_500_123L), attempts.map { it.getLong("sent_at_ms") })
        for (request in attempts) {
            assertEquals(1000L, request.getLong("timestamp"))
            assertEquals("song", request.getString("track_id"))
            assertEquals("Long ago", request.getString("track_name"))
            assertEquals(180123L, request.getLong("duration_ms"))
        }
    }

    @Test fun onlyRetryExplicitRejectionsAndUnsentBodies() {
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("music.example").build()
        fun retry(code: Int, answer: String = "", sent: Boolean = true, permitted: Boolean = true): Boolean {
            val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertTrue(request.body!!.isOneShot())
                if (sent) request.body!!.writeTo(okio.Buffer())
                if (code == 0) throw java.io.IOException()
                okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code).message("fixture").body(answer.toResponseBody("application/json".toMediaType())).build()
            }.build()
            return app.droppedneedle.mobile.retryOffline(http, url, "fixture", "{}") { permitted }
        }
        assertTrue(retry(0, sent = false))
        assertFalse(retry(0))
        assertTrue(retry(401, """{"error":{"code":"UNAUTHORIZED"}}"""))
        assertTrue(retry(200, """{"accepted":false,"services":{}}"""))
        assertFalse(retry(500, """{"accepted":false,"services":{}}"""))
        assertFalse(retry(200, """{"accepted":false}"""))
        assertFalse(retry(200, """{"accepted":true}"""))
        assertTrue(retry(200, """{"accepted":true}""", permitted = false))
    }
}
