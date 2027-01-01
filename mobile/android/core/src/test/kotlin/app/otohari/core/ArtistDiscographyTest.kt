package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtistDiscographyTest {
    @get:Rule val temp = TemporaryFolder()

    private val artistId = "11111111-1111-4111-8111-111111111111"
    private val groupOwned = "22222222-2222-4222-8222-222222222222"
    private val groupMissing = "33333333-3333-4333-8333-333333333333"
    private val groupRequested = "44444444-4444-4444-8444-444444444444"
    private val groupSingle = "55555555-5555-4555-8555-555555555555"

    private fun session(vararg responses: String, calls: MutableList<Request> = mutableListOf()) =
        DroppedNeedle("https://music.example/dn", "otohari", { request, _ ->
            val body = responses[calls.size]
            calls.add(request)
            Reply(if (body == "missing") 404 else 200, body.toByteArray())
        }, { 0 }, {}).Session("test", "Phone")

    @Test fun artistProfileExposesLibraryCountsAndStatsFormatting() = runBlocking {
        val pin = Pin(Kind.Artist, "artist01", "Radiohead", "Band")
        val api = session(
            """{"id":"artist01","name":"Radiohead","artist_mbid":"$artistId","album_count":9,"track_count":108}""",
            """{"type":"Group","country":"GB","tags":["Alternative rock"]}""",
            """{"description":"English rock band."}"""
        )
        val profile = api.artistProfile(pin)
        assertEquals(9, profile.albumCount)
        assertEquals(108, profile.trackCount)
        assertEquals("9 albums · 108 tracks in your library", artistLibraryStats(profile.albumCount, profile.trackCount))
        assertEquals("1 album · 1 track in your library", artistLibraryStats(1, 1))
        assertEquals("4 tracks in your library", artistLibraryStats(null, null, fallbackTracks = 4))
        assertEquals("", artistLibraryStats(null, null, null))
    }

    @Test fun artistDiscographyParsesOwnedMissingAndPendingBuckets() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = session(
            """{
                "albums": [
                    {"id":"$groupOwned","title":"OK Computer","year":1997,"type":"Album","in_library":true,"local_album_id":"alb1","requested":false},
                    {"id":"$groupMissing","title":"Kid A","year":2000,"type":"Album","in_library":false,"requested":false}
                ],
                "eps": [
                    {"id":"$groupRequested","title":"Airbag / How Am I Driving?","year":1998,"type":"EP","in_library":false,"requested":true}
                ],
                "singles": [
                    {"id":"$groupSingle","title":"Creep","year":1992,"type":"Single","in_library":false,"requested":false}
                ],
                "has_more": false,
                "warming": false
            }""",
            calls = calls
        )

        val result = api.artistDiscography(artistId, "Radiohead")
        assertEquals("/dn/api/v3/artists/$artistId/releases", calls.single().url.encodedPath)
        assertEquals("100", calls.single().url.queryParameter("limit"))

        assertEquals(2, result.albums.size)
        val owned = result.albums[0]
        assertTrue(owned.inLibrary)
        assertFalse(owned.requestable)
        assertEquals("alb1", owned.localAlbumId)
        assertEquals(1997, owned.year)

        val missing = result.albums[1]
        assertFalse(missing.inLibrary)
        assertFalse(missing.requested)
        assertTrue(missing.requestable)
        assertEquals(2000, missing.year)

        val ep = result.eps.single()
        assertTrue(ep.requested)
        assertFalse(ep.requestable)
        assertEquals(DiscographyGroup.EPs, ep.group)

        val single = result.singles.single()
        assertEquals("Creep", single.title)
        assertEquals(DiscographyGroup.Singles, single.group)

        val pin = api.resolveDiscographyAlbum(owned)
        assertEquals(Kind.Album, pin.kind)
        assertEquals("alb1", pin.id)
        assertEquals(groupOwned, pin.seed?.album)
    }

    @Test fun discographyCacheIsolatesAccountsAndUpdatesOnRefreshAndRequest() {
        val cache = ArtistDiscographyCache(temp.newFolder("discog"))
        val initial = parseArtistDiscography(
            JSONObject(
                """{
                    "albums":[{"id":"$groupMissing","title":"In Rainbows","year":2007,"in_library":false,"requested":false}],
                    "eps":[],
                    "singles":[]
                }"""
            ),
            "Radiohead"
        )

        cache.write("account-a", artistId, initial, savedAtMs = 1000L)
        assertNull(cache.read("account-b", artistId, "Radiohead"))

        val readBack = requireNotNull(cache.read("account-a", artistId, "Radiohead"))
        assertEquals(1000L, readBack.savedAtMs)
        assertFalse(readBack.discography.albums.single().requested)

        cache.markRequested("account-a", artistId, "Radiohead", groupMissing)
        val afterRequest = requireNotNull(cache.read("account-a", artistId, "Radiohead"))
        assertTrue(afterRequest.discography.albums.single().requested)
        assertFalse(afterRequest.discography.albums.single().requestable)

        val refreshed = parseArtistDiscography(
            JSONObject(
                """{
                    "albums":[{"id":"$groupMissing","title":"In Rainbows","year":2007,"in_library":true,"local_album_id":"alb9","requested":false}],
                    "eps":[{"id":"$groupRequested","title":"Com Lag","year":2004,"in_library":false,"requested":false}],
                    "singles":[]
                }"""
            ),
            "Radiohead"
        )
        cache.write("account-a", artistId, refreshed, savedAtMs = 2000L)
        val afterRefresh = requireNotNull(cache.read("account-a", artistId, "Radiohead"))
        assertEquals(2000L, afterRefresh.savedAtMs)
        assertTrue(afterRefresh.discography.albums.single().inLibrary)
        assertEquals(1, afterRefresh.discography.eps.size)
    }

    @Test fun discographyCacheFailureIsNonFatalAndDoesNotOverwriteOtherData() {
        val blocked = temp.newFile("not-a-directory").apply { writeText("keep") }
        val cache = ArtistDiscographyCache(blocked)
        val sample = parseArtistDiscography(JSONObject("""{"albums":[],"eps":[],"singles":[]}"""), "Artist")
        assertFalse(cache.write("account", artistId, sample))
        assertEquals("keep", blocked.readText())
        val dir = temp.newFolder("discography")
        val writable = ArtistDiscographyCache(dir)
        assertTrue(writable.write("account", artistId, sample))
        val target = dir.listFiles()!!.single()
        assertTrue(target.delete() && target.mkdir())
        assertFalse(writable.write("account", artistId, sample))
        assertEquals(listOf(target), dir.listFiles()!!.toList())
    }

    @Test fun discographyCacheIgnoresCorruptFiles() {
        val dir = temp.newFolder("corrupt-discog")
        val cache = ArtistDiscographyCache(dir)
        val sample = parseArtistDiscography(JSONObject("""{"albums":[],"eps":[],"singles":[]}"""), "Artist")
        cache.write("account-a", artistId, sample)
        val files = dir.listFiles().orEmpty()
        assertEquals(1, files.size)
        files.single().writeText("{not-json")
        assertNull(cache.read("account-a", artistId, "Artist"))
    }
}
