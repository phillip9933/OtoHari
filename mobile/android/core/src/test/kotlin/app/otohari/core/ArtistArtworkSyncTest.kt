package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtistArtworkSyncTest {
    @get:Rule val temp = TemporaryFolder()
    private val art = ViewedKind.Artwork
    private val picture = "GIF89a012345".toByteArray()
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val path = "/dn/api/v3/library/artists"
    private val calls = mutableListOf<Request>()

    private fun session(cache: ViewedMedia, reply: suspend (Request) -> Reply) =
        DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls.add(request)
            reply(request)
        }, { 0 }, {}).Session("test", "Phone").also { it.viewedMedia = cache }
    private fun page(items: String, next: String? = null) =
        Reply(200, """{"total":4,"items":[$items],"next":${next?.let { "\"$it\"" } ?: "null"}}""".toByteArray())

    @Test fun syncRefreshesUniqueArtistsAndOfflineUsesMosaicWhenPortraitMissing() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val cursor = "next/+&after=abc"
        val api = session(cache) { request ->
            when (request.url.encodedPath) {
                path -> {
                    assertEquals("100", request.url.queryParameter("limit"))
                    if (request.url.queryParameter("after") == null)
                        page("""{"id":"a","artist_mbid":"$mbid"},{"id":"b","art_missing":true}""", cursor)
                    else {
                        assertEquals(cursor, request.url.queryParameter("after"))
                        page("""{"id":"a"},{"id":"c","artist_mbid":"$mbid","art_missing":true},{"id":"d"}""")
                    }
                }
                "/dn/api/v3/covers/artist/$mbid" -> Reply(202, byteArrayOf())
                "$path/a/artwork", "$path/c/artwork" -> {
                    assertEquals("no-cache", request.header("Cache-Control"))
                    assertEquals("500", request.url.queryParameter("size"))
                    Reply(200, picture)
                }
                "$path/d/artwork" -> Reply(404, byteArrayOf())
                else -> error("Unexpected artwork request")
            }
        }
        val reports = mutableListOf<ArtworkProgress>()
        assertEquals(ArtworkProgress(4, 4, 2), api.syncArtistArtwork(cache) { reports.add(it) })
        assertEquals(listOf(0, 1, 2, 2, 3, 4), reports.map { it.checked })
        assertTrue(calls.all { it.url.host == "music.example" && it.header("Authorization") != null })
        assertEquals(2, cache.usage(art).count)
        api.offlineOnly = true
        val seed = RadioSeed(mbid, null, null, null)
        assertArrayEquals(picture, api.artistImage(Pin(Kind.Artist, "a", "Artist", seed = seed)))
        assertNull(api.artistImage(Pin(Kind.Artist, "b", "Artist")))
        assertEquals(6, calls.size)
    }

    @Test fun bypassesFreshPortraitAndDoesNotRepeatSharedMbid() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        cache.store(cache.lookup(art, "covers/artist/$mbid")!!, "GIF89a654321".toByteArray())
        val api = session(cache) { request ->
            if (request.url.encodedPath == path) page("""{"id":"a","artist_mbid":"$mbid"},{"id":"b","artist_mbid":"$mbid"}""")
            else Reply(200, picture)
        }
        assertEquals(1, api.syncArtistArtwork(cache).updated)
        assertArrayEquals(picture, cache.lookup(art, "covers/artist/$mbid")!!.data)
        assertEquals(2, calls.size)
    }

    @Test fun blocksDisabledOfflineAndOtherListenersBeforeNetwork() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val api = session(cache) { error("Offline request") }
        suspend fun failure() = (runCatching { api.syncArtistArtwork(cache) }.exceptionOrNull() as ArtworkSyncFailure).reason
        api.offlineOnly = true
        assertEquals(ArtworkSyncFailure.Reason.Offline, failure())
        api.offlineOnly = false
        api.viewedMedia = ViewedMedia(temp.newFolder())
        assertEquals(ArtworkSyncFailure.Reason.Changed, failure())
        api.viewedMedia = cache
        cache.configure(art, 0)
        assertEquals(ArtworkSyncFailure.Reason.Disabled, failure())
        assertTrue(calls.isEmpty())
    }

    @Test fun refusesRepeatedCursorsAndRepeatedArtistsWithAdvancingCursors() = runBlocking {
        for (sameCursor in listOf(true, false)) {
            calls.clear()
            val cache = ViewedMedia(temp.newFolder())
            val api = session(cache) {
                page("""{"id":"a","art_missing":true}""", if (sameCursor) "next" else calls.size.toString())
            }
            val error = runCatching { api.syncArtistArtwork(cache) }.exceptionOrNull() as ArtworkSyncFailure
            assertEquals(ArtworkSyncFailure.Reason.RepeatedPage, error.reason)
            assertEquals(2, calls.size)
        }
    }

    @Test fun noMosaicOrUnsafeResponseOnAuthServerOrContentErrors() = runBlocking {
        for (status in listOf(401, 403, 503, 200)) {
            calls.clear()
            val cache = ViewedMedia(temp.newFolder())
            val api = session(cache) { request ->
                if (request.url.encodedPath == path) page("""{"id":"a","artist_mbid":"$mbid"}""")
                else Reply(status, "<html>sign in</html>".toByteArray())
            }
            val error = runCatching { api.syncArtistArtwork(cache) }.exceptionOrNull()
            assertTrue(if (status == 401) error is SessionExpired else error is IOException)
            assertEquals(2, calls.size)
            assertEquals(0, cache.usage(art).count)
        }
    }

    @Test fun cacheClearDuringImagePreventsLateWriteAndStopsQueue() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val api = session(cache) { request ->
            if (request.url.encodedPath == path) page("""{"id":"a"},{"id":"b"}""")
            else {
                cache.configure(art, 64, clear = true)
                Reply(200, picture)
            }
        }
        val error = runCatching { api.syncArtistArtwork(cache) }.exceptionOrNull() as ArtworkSyncFailure
        assertEquals(ArtworkSyncFailure.Reason.Changed, error.reason)
        assertEquals(2, calls.size)
        assertEquals(0, cache.usage(art).count)
    }

    @Test fun cancellingPreventsLateWriteAndReleasesExclusiveSyncLock() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val api = session(cache) { request ->
            if (request.url.encodedPath == path) page("""{"id":"a"},{"id":"b"}""")
            else {
                started.complete(Unit)
                withContext(NonCancellable) { reply.await() }
                Reply(200, picture)
            }
        }
        val sync = launch { api.syncArtistArtwork(cache) }
        started.await()
        val error = runCatching { api.syncArtistArtwork(cache) }.exceptionOrNull() as ArtworkSyncFailure
        sync.cancel()
        reply.complete(Unit)
        sync.join()
        assertEquals(ArtworkSyncFailure.Reason.Running, error.reason)
        assertEquals(2, calls.size)
        assertEquals(0, cache.usage(art).count)
        assertEquals(2, api.syncArtistArtwork(cache).updated)
    }
}
