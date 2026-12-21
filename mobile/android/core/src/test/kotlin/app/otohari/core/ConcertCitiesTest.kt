package app.otohari.core

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConcertCitiesTest {
    private val calls = mutableListOf<okhttp3.Request>()
    private fun session(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { req, _ ->
        val value = data[calls.size]
        calls.add(req)
        if (value == "expired") throw SessionExpired()
        val status = when (value) { "missing" -> 404; "offline" -> 503; "conflict" -> 409; else -> 200 }
        Reply(status, value.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    private val a = ConcertCity("Tokyo", "JP", 35.5, 139.5, 20.75)
    private val b = ConcertCity("Osaka", null, 34.7, 135.5, 32.0)
    private val c = ConcertCity("Nara", "JP", 34.68, 135.8, 16.0)
    private fun cities(vararg values: ConcertCity) = values.joinToString(",", """{"items":[""", "]}") { it.json().toString() }

    @Test fun cityQueryCountsMatchTheServer() {
        assertNull(concertCityQuery(" 𠮷 "))
        assertEquals("𠮷野", concertCityQuery("  𠮷野 "))
        assertEquals("𠮷野".repeat(50), concertCityQuery("𠮷野".repeat(50)))
        assertNull(concertCityQuery("𠮷野".repeat(51)))
    }

    @Test fun searchAndSavePreserveOtherDeviceChanges() = runBlocking {
        val query = """{"items":[{"name":" Osaka ","country":"Japan","region":"Kansai","latitude":34.7,"longitude":135.5}]}"""
        val fresh = c.copy(radius = 21.5)
        val api = session(cities(a, c), query, cities(fresh, a), cities(fresh, a.copy(radius = 80.0), b))
        val original = api.concertCities()!!
        api.saveConcertCities(original)
        assertEquals(1, calls.size)
        val match = api.searchCities("  大阪 + &  ").single()
        assertEquals("Osaka, Kansai, Japan", match.label)
        assertEquals(b, match.city)
        assertEquals("大阪 + &", calls[1].url.queryParameter("q"))
        assertEquals("/dn/api/v3/following/concerts/city-search", calls[1].url.encodedPath)
        val draft = original.resize(a, 80.0).add(match.city).add(b)
        assertTrue(20.75 in draft.radii(draft.items.first()))
        api.saveConcertCities(draft)
        assertEquals(listOf("GET", "GET", "GET", "PUT"), calls.map { it.method })
        val call = calls.last()
        assertEquals("/dn/api/v3/following/concerts/cities", call.url.encodedPath)
        assertEquals("Bearer token", call.header("Authorization"))
        val buffer = Buffer()
        call.body!!.writeTo(buffer)
        val rows = JSONObject(buffer.readUtf8()).getJSONArray("items")
        assertEquals(listOf("Nara", "Tokyo", "Osaka"), List(3) { rows.getJSONObject(it).getString("city_name") })
        assertEquals(21.5, rows.getJSONObject(0).getDouble("radius_km"), 0.0)
        assertEquals(80, rows.getJSONObject(1).getInt("radius_km"))
    }

    @Test fun retryChecksWhetherTheFirstSaveReachedDnBeforeWritingAgain() = runBlocking {
        val api = session(cities(a), cities(a), "{}", cities(c, a, b))
        val draft = api.concertCities()!!.add(b)
        assertTrue(runCatching { api.saveConcertCities(draft) }.isFailure)
        api.saveConcertCities(draft)
        assertEquals(listOf("GET", "GET", "PUT", "GET"), calls.map { it.method })
    }

    @Test fun conflictingSameCityEditsAndLimitNeverOverwrite() = runBlocking {
        val api = session(cities(a), cities(a.copy(radius = 64.0)), cities(), cities(), cities(a), "conflict")
        val draft = api.concertCities()!!
        assertFalse(draft.remove(a).add(a.copy(radius = 32.0)).dirty)
        for (edit in listOf(draft.remove(a), draft.resize(a, 80.0))) {
            try { api.saveConcertCities(edit); fail() } catch (_: AnswerChanged) {}
        }
        api.saveConcertCities(draft.remove(a))
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.method == "GET" })
        try { api.saveConcertCities(draft.remove(a)); fail() } catch (_: AnswerChanged) {}
        val many = List(50) { a.copy(latitude = it.toDouble(), longitude = 0.0) }
        val full = ConcertPlan(many)
        assertTrue(full.full)
        assertSame(full, full.add(a))
        try { ConcertPlan(emptyList()).add(a).merge(many); fail() } catch (_: AnswerChanged) {}
    }

    @Test fun malformedAndUnsupportedDoNotBecomeEmptyLists() = runBlocking {
        val api = session("missing", cities(a, a), cities(a).replace("20.75", "true"),
            cities(a).replace("20.75", "501"), cities(a).replace("20.75", """20.75,"zone":"east" """), "offline", "expired")
        assertNull(api.concertCities())
        repeat(4) { assertTrue(runCatching { api.concertCities() }.isFailure) }
        assertTrue(runCatching { api.searchCities(" x ") }.isFailure)
        assertTrue(runCatching { api.searchCities("test") }.isFailure)
        try { api.markFollowingSeen(ExploreSection.Concerts); fail() } catch (_: SessionExpired) {}
    }

    @Test fun onlyFullFollowingViewsAcknowledgeLists() = runBlocking {
        val api = session("""{"items":[],"configured":false}""", """{"items":[{}]}""", """{"items":[{"artist_name":"A"}]}""",
            """{"items":[{"title":"New"}]}""", """{"count":0}""", "missing", "offline")
        assertNull(api.explore(ExploreSection.Concerts).seenSection)
        assertNull(api.explore(ExploreSection.Releases).seenSection)
        val events = api.explore(ExploreSection.Concerts)
        val albums = api.explore(ExploreSection.Releases)
        api.markFollowingSeen(ExploreSection.Following)
        assertEquals(List(4) { "GET" }, calls.map { it.method })
        api.markFollowingSeen(events.seenSection!!)
        api.markFollowingSeen(albums.seenSection!!)
        assertEquals(listOf("concerts", "new-releases").map { "/dn/api/v3/following/" + it + "/seen" },
            calls.takeLast(2).map { it.url.encodedPath })
        assertTrue(calls.takeLast(2).all { it.method == "POST" && it.body?.contentLength() == 0L })
        assertTrue(runCatching { api.markFollowingSeen(ExploreSection.Concerts) }.isFailure)
    }
}
