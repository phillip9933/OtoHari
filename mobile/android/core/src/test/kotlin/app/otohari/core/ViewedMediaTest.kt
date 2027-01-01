package app.otohari.core

import java.io.File
import java.net.ConnectException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ViewedMediaTest {
    @get:Rule val temp = TemporaryFolder()
    private val lyrics = ViewedKind.Lyrics
    private val art = ViewedKind.Artwork
    private val text = """{"text":"hello"}""".toByteArray()
    private val song = Track("private-track", "Song", "", "", "album")
    private val gif = "GIF89a012345".toByteArray()
    private var time = 123L
    private var requests = 0
    private fun session(cache: ViewedMedia, fetch: () -> Reply) =
        DroppedNeedle("https://music.example/dn", "client", { _, _ -> requests++; fetch() }, { 0 }, {})
            .Session("test", "TV").also { it.viewedMedia = cache }

    @Test fun versionedAlbumViewsReplaceOnlyTheChangedCoverAndRetainOfflineAccess() = runBlocking {
        var version = "42"
        val versions = mutableListOf<String?>()
        val api = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            val url = request.url
            if (url.encodedPath.endsWith("/library/albums")) {
                Reply(200, """{"items":[{"id":"album","cover_version":$version},{"id":"other","cover_version":"bad"}]}""".toByteArray())
            } else {
                assertEquals("/dn/api/v3/covers/album/album", url.encodedPath)
                assertEquals("500", url.queryParameter("size"))
                versions += url.queryParameter("v")
                Reply(200, gif + versions.size.toByte())
            }
        }, { 0 }, {}).Session("test", "TV").also { it.viewedMedia = ViewedMedia(temp.newFolder()) }
        api.cover("album") // DN 3.5
        api.read("library/albums")
        assertNull(api.coverVersion("other"))
        val first = api.cover("album")
        assertArrayEquals(first, api.cover(song))
        version = "9007199254740993"
        api.read("library/albums")
        val latest = api.cover(song)
        assertFalse(first!!.contentEquals(latest))
        assertEquals(listOf(null, "42", version), versions)
        assertArrayEquals(latest, api.cachedArtwork("album", null, null))
        assertEquals(1, api.viewedMedia!!.usage(art).count)
        api.offlineOnly = true
        assertArrayEquals(latest, api.cover("album"))
    }

    @Test fun rechecksUnversionedLyricsWithoutSacrificingAnOfflineCopy() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val key = "library/tracks/private-track/lyrics"
        cache.store(cache.lookup(lyrics, key)!!, text)
        val api = session(cache) { Reply(200, """{"text":"updated"}""".toByteArray()) }
        api.offlineOnly = true
        assertEquals("hello", api.lyrics(song).single().text)
        api.offlineOnly = false
        repeat(2) { assertEquals("updated", api.lyrics(song).single().text) }
        assertEquals(1, requests)
    }

    @Test fun archiveRefreshChecksAdminAndAlbumThenReplacesOnlyOneCachedImage() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val record = """{"id":"a","release_group_mbid":"$group"}"""
        val admin = """{"id":"u","role":"admin"}"""
        val user = """{"id":"u","role":"trusted"}"""
        val outcome = """{"outcome":"found","has_local_art":true,"prefer_local_cover_art":true,"cover_hash":"${"a".repeat(64)}"}"""
        val images = listOf("GIF89a012345", "GIF89a678912", "GIF89a567890")
        val replies = listOf(images[0], images[1], record, user, admin, user, admin, record.replace(group,""), admin, record, outcome, images[2])
        val calls = mutableListOf<okhttp3.Request>()
        val api = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls.add(request)
            Reply(200, replies[calls.lastIndex].toByteArray())
        }, { 0 }, {}).Session("test", "TV").also { it.viewedMedia = ViewedMedia(temp.newFolder()) }
        api.cover("a")
        api.cover("b")
        val pin = Pin(Kind.Album, "a", "Record")
        val profile = api.albumProfile(pin)
        assertNull(api.albumCoverTarget(pin, profile))
        val target = api.albumCoverTarget(pin, profile)!!
        repeat(2) { assertTrue(runCatching { api.refreshAlbumCover(target) }.exceptionOrNull() is RequestChanged) }
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(api.refreshAlbumCover(target).contains("prefers local artwork"))
        val post = calls.single { it.method == "POST" }
        assertEquals("/dn/api/v3/covers/refresh", post.url.encodedPath)
        assertEquals("""{"local_album_id":"a"}""", okio.Buffer().also { post.body!!.writeTo(it) }.readUtf8())
        assertEquals("no-cache", calls.last().header("Cache-Control"))
        api.offlineOnly = true
        assertArrayEquals(images[2].toByteArray(), api.cover("a"))
        assertArrayEquals(images[1].toByteArray(), api.cover("b"))
    }

    @Test fun recoveredPlaylistArtSurvivesRestartWithoutLeakingToOtherSongs() = runBlocking {
        val root = temp.newFolder()
        val missing = song.copy(albumId = "")
        val first = session(ViewedMedia(root)) {
            if (requests == 1) Reply(200, """{"items":[{"id":"private-track","album_id":"a"}]}""".toByteArray())
            else Reply(200, gif)
        }
        assertArrayEquals(gif, first.cover(missing))
        assertArrayEquals(gif, first.cover(missing))
        val restored = session(ViewedMedia(root)) { error("Unexpected network access") }
        restored.offlineOnly = true
        assertArrayEquals(gif, restored.cover(missing))
        assertNull(restored.cover(missing.copy(id = "other")))
        assertEquals(2, requests)
    }

    @Test fun offlineRestartSharesAlbumsButNotAccountsOrPlaylistChecks() = runBlocking {
        val root = temp.newFolder()
        val first = session(ViewedMedia(root)) { Reply(200, gif) }
        assertArrayEquals(gif, first.cover(song))
        assertArrayEquals(gif, first.artwork("album:album"))
        assertEquals(1, requests)
        first.artwork("playlist:one")
        first.artwork("playlist:one")
        assertEquals(3, requests)
        val restored = session(ViewedMedia(root)) { error("offline") }
        restored.offlineOnly = true
        assertArrayEquals(gif, restored.cover(song))
        assertNull(session(ViewedMedia(temp.newFolder())) { error("cache only") }.cachedArtwork("album", null, null))
        assertTrue(root.walk().filter(File::isFile).all { it.name.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun clearDisableAndSignOutFenceLateWrites() = runBlocking {
        val root = temp.newFolder()
        val cache = ViewedMedia(root)
        val old = cache.lookup(lyrics, "a")!!
        cache.store(cache.lookup(art, "b")!!, gif)
        cache.configure(lyrics, 8, clear = true)
        cache.store(old, text)
        assertEquals(0, cache.usage(lyrics).count)
        assertEquals(1, cache.usage(art).count)
        cache.configure(lyrics, 0)
        assertNull(cache.lookup(lyrics, "a"))
        val late = cache.lookup(art, "a")!!
        cache.forget()
        cache.store(late, gif)
        assertFalse(root.exists())
    }

    @Test fun rejectsInvalidEntriesAndEvictsLeastRecentlyRead() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        cache.store(cache.lookup(art, "bad")!!, "<html>not an image</html>".toByteArray())
        cache.store(cache.lookup(lyrics, "bad")!!, ByteArray(524289))
        assertEquals(0, cache.usage(art).count)
        val large = ("{\"text\":\"" + "x".repeat(490000) + "\"}").toByteArray()
        for (i in 1..5) cache.store(cache.lookup(lyrics, "$i")!!, large)
        cache.lookup(lyrics, "1")
        cache.configure(lyrics, 2)
        assertEquals(4, cache.usage(lyrics).count)
        assertNull(cache.lookup(lyrics, "2")!!.data)
        assertArrayEquals(large, cache.lookup(lyrics, "1")!!.data)
    }

    @Test fun refreshWinsAgainstLateSuccessAndLateDeletion() = runBlocking {
        val cache = ViewedMedia(temp.newFolder())
        val old = cache.lookup(lyrics, "a")!!
        cache.store(cache.lookup(lyrics, "a")!!, text)
        cache.store(old, null)
        val current = cache.lookup(lyrics, "a")!!
        assertArrayEquals(text, current.data)
        cache.store(cache.lookup(lyrics, "a")!!, null)
        cache.store(current, text)
        assertEquals(0, cache.usage(lyrics).count)
    }

    @Test fun lyricRefreshBypassesFreshCopyAndSurfacesFailureWithoutEviction() = runBlocking {
        val cache = ViewedMedia(temp.newFolder(), now = { time })
        var fetch: () -> Reply = { Reply(200, text) }
        val account = session(cache) { fetch() }
        assertEquals("hello", account.lyrics(song).single().text)
        for (bad in listOf<() -> Reply>({ throw ConnectException() }, { Reply(503, byteArrayOf()) },
            { Reply(200, """{"text":null,"lines":[]}""".toByteArray()) })) {
            fetch = bad
            assertTrue(runCatching { account.lyrics(song, refresh = true) }.isFailure)
            assertEquals("hello", account.lyrics(song).single().text)
        }
        fetch = { Reply(200, """{"text":"new"}""".toByteArray()) }
        assertEquals("new", account.lyrics(song, refresh = true).single().text)
        assertEquals("new", account.lyrics(song).single().text)
        assertEquals(5, requests)
    }

    @Test fun staleOfflineAndTransportOnlyNeverMaskExpiryOrDeletion() = runBlocking {
        val cache = ViewedMedia(temp.newFolder(), now = { time })
        var fetch: () -> Reply = { Reply(200, text) }
        val account = session(cache) { fetch() }
        assertEquals("hello", account.lyrics(song).single().text)
        time += 604799
        account.lyrics(song)
        assertEquals(1, requests)
        time++
        fetch = { throw ConnectException() }
        assertEquals("hello", account.lyrics(song).single().text)
        assertEquals(2, requests)
        account.offlineOnly = true
        assertEquals("hello", account.lyrics(song).single().text)
        assertEquals(2, requests)
        account.offlineOnly = false
        fetch = { throw SessionExpired() }
        try { account.lyrics(song); fail() } catch (_: SessionExpired) {}
        fetch = { Reply(200, """{"text":"new"}""".toByteArray()) }
        assertEquals("new", account.lyrics(song).single().text)
        fetch = { Reply(404, byteArrayOf()) }
        assertTrue(account.lyrics(song, refresh = true).isEmpty())
        assertEquals(0, cache.usage(lyrics).count)
    }
}
