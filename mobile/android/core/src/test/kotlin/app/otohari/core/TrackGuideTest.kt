package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TrackGuideTest {
    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    private val mixedStation = """{"sections":[{"key":"radio_sections","content":{"shape":"shelves","shelves":[{
            "title":"Radio: Sundown","radio_seed_type":"genre","radio_seed_id":"Jazz",
            "items":[
                {"kind":"genre","name":"Cool jazz"},
                {"kind":"artist","name":"Miles","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"June"},
                {"kind":"album","title":"Dusk","artist_name":"June","in_library":true,"local_id":"album1"},
                {"kind":"album","title":"Another Dusk","artist_name":"Miles","in_library":true,"local_id":"album2"},
                {"kind":"album","title":"Unlinked","artist_name":"June"},
                {"kind":"album","title":"Duplicate","in_library":true,"local_id":"album1"},
                {"kind":"artist","name":"Duplicate artist","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"Miles"}
            ]}]}}]}"""

    @Test fun stationGroupsKeepTrackOccurrencesAndDoNotReorderCharts() = runBlocking {
        val api = client(mixedStation)
        val station = api.homePicks(listOf(HomeShelf.Stations)).stations.single()
        val page = api.guidePage(station)
        assertEquals(listOf("Dusk", "Another Dusk", "Dawn", "Dawn", "Miles", "Cool jazz", "Unlinked"), page.items.map { it.title })
        assertEquals(listOf("Albums", null, "Tracks", null, "Artists", "Genres", "Other recommendations"),
            page.items.indices.map { page.heading(it) })
        assertEquals("曲", page.heading(2, AppLanguage.ja))
        assertNull(page.heading(-1))
        assertNull(page.heading(page.items.size))
        assertEquals("June", page.items[2].subtitle)
        assertEquals("Miles", page.items[3].subtitle)
        assertTrue(page.items[2].canLookUp)
        val chart = api.guidePage(DiscoverGuide("Chart", station.items))
        assertEquals("Cool jazz", chart.items.first().title)
        assertEquals(9, chart.items.size)
        assertNull(chart.heading(0))
        assertEquals(1, calls.size)
    }

    @Test fun homeGuidesUseOneDiscoverReadAndRefreshIndependently() = runBlocking {
        val api = client(guideDocument, """{"sections":[]}""")
        val order = listOf(HomeShelf.Highlights, HomeShelf.Stations)
        val home = api.homePicks(order)
        assertEquals(order, home.visible)
        assertEquals(1, calls.size)
        assertEquals(home.picks.single().pin, home.stations.single().station)
        assertTrue(home.picks.single().art.parts.isNotEmpty())
        assertTrue(home.highlights.any { it.releases })
        val fresh = home.replacing(api.homePicks(listOf(HomeShelf.Highlights)))
        assertTrue(fresh.highlights.isEmpty())
        assertEquals(listOf(HomeShelf.Stations), fresh.visible)
        assertEquals(home.stations, fresh.stations)
    }

    @Test fun discoverOrderSeparatesStationsFromRecommendationsWithoutChangingPlayback() = runBlocking {
        val page = BrowseSource(Destination.Discover).load(client(guideDocument), HomeLayout.restore())
        val layout = DiscoverLayout.restore("gaps_in_your_artists,radio_sections,new_from_your_artists,suggestions")
        val rows = layout.rows(page.picks, page.guides)
        assertEquals(layout.sections, rows.map { it.block })
        assertEquals("Release", rows[0].guides.single().hint)
        assertNull(rows[0].guides.single().items.single().local)
        assertEquals(page.guides.first().station, rows[1].rows.single().pin)
        assertTrue(rows[2].guides.single().releases)
        assertFalse(rows.last().guides.single().items.single().canPlay)
        assertEquals(3, rows.flatMap { it.guides }.size)
        assertTrue(layout.toggle(DiscoverBlock.Stations).rows(page.picks, page.guides).flatMap { it.rows }.isEmpty())
        assertEquals(1, calls.size)
    }

    @Test fun discoverDraftDoesNotStoreNamesOrLoseUnknownRows() {
        val current = DiscoverLayout.restore("weekly_set,future,radio_sections,later,genre_list,later")
        val display = ShelfDisplay(true, columns = 5)
        val draft = current.move(DiscoverBlock.Later, -1).move(DiscoverBlock.Genres, -1)
            .style(DiscoverBlock.Genres, display).toggle(DiscoverBlock.Past)
        assertEquals("later,future,genre_list,weekly_set,radio_sections,past_weeks", draft.order)
        assertEquals(listOf(DiscoverBlock.Week, DiscoverBlock.Later), current.shortcuts)
        assertEquals(draft, DiscoverLayout.restore(draft.order) { draft.displays[it]?.encode() })
        assertEquals(draft, draft.move(DiscoverBlock.Later, -1))
        assertEquals(DiscoverLayout(), DiscoverLayout.restore("garbage,,"))
        val collision = listOf(Pick(Pin(Kind.Genre, "g", "Genre"), "Radio stations"),
            Pick(Pin(Kind.Radio, "r", "Station"), "Radio stations"),
            Pick(Pin(Kind.Album, "a", "Album"), "Radio stations"))
        val rows = DiscoverLayout().rows(collision, emptyList())
        assertEquals(3, rows.map { it.id }.distinct().size)
        assertEquals(3, rows.flatMap { it.rows }.size)
        assertTrue(DiscoverLayout.restore("later").rows(collision, emptyList()).isEmpty())
    }

    private val charts = """
{
 "sections":[
  {"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"title":"Mix","tracks":[
    {"title":"Song","artist_name":"Artist","recording_mbid":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74",
     "release_group_mbid":"12345678-1234-1234-1234-123456789abc","cover_url":"https://external.invalid/song"},
    {"title":"Next","artist_name":"Others","recording_mbid":"bad"}]}}},
  {"key":"top_picks","content":{"shape":"picks","picks":{"title":"Mix","items":[
    {"album":{"title":"New","artist_name":"Artist","in_library":false},"reason":"Your picks"}]}}},
  {"key":"globally_trending","content":{"shape":"shelf","shelf":{"title":"Mix","items":[
    {"kind":"artist","local_id":"band","in_library":true,"name":"Band"}]}}},
  {"key":"future","content":{"shape":"shelf","shelf":{"title":"Mix","items":[
    {"kind":"artist","name":"Other"}]}}}
 ]
}
    """

    @Test fun selectedChartsShareOneReadAndRetainOrderThroughRefresh() = runBlocking {
        val session = client(charts, """{"sections":[]}""")
        val shelves = listOf(HomeShelf.Worldwide, HomeShelf.TopPicks, HomeShelf.Highlights, HomeShelf.Exploration)
        val first = session.homeBoard(shelves + HomeShelf.Gaps)
        assertEquals(1, calls.size)
        assertEquals(shelves, first.visible)
        assertEquals("Other", first.highlights.single().hint)
        assertEquals("Band", first.guides(HomeShelf.Worldwide).single().hint)
        assertEquals("Your picks", first.guides(HomeShelf.TopPicks).single().items.single().note)
        val refresh = first.replacing(session.homePicks(listOf(HomeShelf.TopPicks)))
        assertEquals(shelves - HomeShelf.TopPicks, refresh.visible)
        assertEquals("Other", refresh.highlights.single().hint)
        assertEquals("Song · Next", refresh.guides(HomeShelf.Exploration).single().hint)
    }

    @Test fun dedicatedChartsKeepCatalogAndLocalResultsSeparate() = runBlocking {
        val session = client(charts, """{"items":[{"id":"file","title":"Song","artist_name":"Artist","album_id":"album","album_title":"Album","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}]}""")
        val page = BrowseSource(Destination.Discover).load(session, HomeLayout.restore())
        val standard = DiscoverLayout().rows(page.picks, page.guides)
        assertEquals(listOf("band"), standard.flatMap { it.rows }.map { it.pin.id })
        assertEquals(3, standard.flatMap { it.guides }.size)
        val layout = DiscoverLayout.restore("top_picks,globally_trending,from_your_shelves,suggestions,weekly_exploration")
        val rows = layout.rows(page.picks, page.guides)
        assertEquals(layout.sections - DiscoverBlock.Albums, rows.map { it.block })
        assertEquals(listOf("New", "Band", "Other", "Song · Next"), rows.map { it.guides.single().hint })
        val chart = rows.last().guides.single()
        assertTrue(chart.preview(0).cards.isEmpty())
        val tile = chart.preview(1).cards.single()
        assertEquals("group:12345678-1234-1234-1234-123456789abc", tile.tile)
        val song = requireNotNull(tile.guide).items.single()
        assertTrue(song.canLookUp)
        assertFalse(song.canPlay)
        assertFalse(chart.items.last().canLookUp)
        assertEquals(1, calls.size)
        assertEquals("file", session.guideTrack(song)?.id)
        assertEquals(2, calls.size)
    }

    @Test fun weeklyUntaggedSongsSearchOnlyAfterSelectionAndCheckEveryPage() = runBlocking {
        val week = """{"sections":[{"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"tracks":[
            {"title":"Café + One","artist_name":"Band","album_name":"Live"},
            {"title":"Café + One","artist_name":"Band","album_name":"Studio"},
            {"title":"Café + One","artist_name":"Band","album_name":"Live"},
            {"title":"No credit"},{"title":"Broken","artist_name":"Band","recording_mbid":"invalid"}
        ]}}}]}"""
        val page = """{"items":[{"id":"studio","title":"Café + One","artist_name":"Band","album_title":"Studio","album_id":"two"},
          {"id":"other","title":"Café + One","artist_name":"Another","album_title":"Live","album_id":"three"}],"next":"B+/="}"""
        val last = """{"items":[{"id":"stage","title":" CAFE\u0301 + One ","artist_name":"","album_artist_name":"BAND","album_title":"live","album_id":"one","duration_seconds":123}]}"""
        val session = client(week, page, last)
        val rows = session.homePicks(listOf(HomeShelf.Exploration)).guides(HomeShelf.Exploration).single().items
        assertEquals(listOf(true, true, true, false, false), rows.map { it.canLookUp })
        assertNotNull(rows.first().trackPreview)
        assertEquals(1, calls.size)
        val result = GuideBatch.choices(rows).single().resolve(session)
        assertEquals(listOf("stage", "studio", "stage"), result.map { it.id })
        assertEquals(123.0, result.first().durationSeconds!!, 0.0)
        assertEquals(3, calls.size)
        assertEquals("/dn/api/v3/library/tracks", calls.last().url.encodedPath)
        assertEquals("Café + One", calls.last().url.queryParameter("q"))
        assertEquals("B+/=", calls.last().url.queryParameter("after"))
    }

    @Test fun chartPrefersRecordingAndSkipsConflictsDuplicatesAndIncompletePages() = runBlocking {
        val id = "514914c2-19cb-4909-930b-c271b6d672af"
        val group = "12345678-1234-1234-1234-123456789abc"
        val document = """{"sections":[{"key":"globally_trending","content":{"shape":"shelf","shelf":{
          "source":"listenbrainz","type":"tracks","items":[{"kind":"track","title":"Song","artist_name":"Band",
          "album_name":"Live","musicbrainz_id":"$id","release_group_mbid":"$group"}]}}}]}"""
        val page = """{"items":[{"id":"one","title":"Song","artist_name":"Band","album_id":"record","album_title":"Live"}]}"""
        val next = page.dropLast(1) + ""","next":"two"}"""
        fun tag(key: String, value: String) = page.replace(""""id":"one"""", """"id":"tagged","$key":"$value"""")
        val session = client(document, next, tag("recording_mbid", id), page, tag("recording_mbid", group),
            tag("release_group_mbid", id), next, page.replace("one", "copy"), next, """{"items":[],"next":"more"}""")
        val song = session.homePicks(listOf(HomeShelf.Worldwide)).guides(HomeShelf.Worldwide).single().items.single()
        assertFalse(song.canPlay)
        assertTrue(song.canLookUp)
        assertEquals("tagged", session.guideTrack(song)?.id)
        assertEquals("one", session.guideTrack(song)?.id)
        repeat(4) { assertNull(session.guideTrack(song)) }
    }

    private val guideDocument = """
{
  "sections": [
    {
      "key": "radio_sections",
      "content": {
        "shape": "shelves",
        "shelves": [
          {
            "title": "Radio: Station",
            "radio_seed_id": "R&B",
            "radio_seed_type": "genre",
            "fallback_message": "Based on your listens",
            "source": "local",
            "type": "tracks",
            "items": [
              {
                "kind": "album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "title": "Release",
                "artist_name": "Artist",
                "requested": false,
                "in_library": false,
                "local_id": "untrusted",
                "cover_url": "https://outside.invalid/test"
              },
              {
                "kind": "track",
                "title": "Song",
                "artist_name": "Artist",
                "album_name": "Album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "local_album_id": "album"
              },
              {
                "kind": "genre",
                "name": "Rock"
              },
              {
                "kind": "artist",
                "name": "Artist",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc"
              },
              {
                "kind": "future"
              }
            ]
          }
        ]
      }
    },
    {
      "content": {
        "shape": "gaps",
        "gaps": [
          {
            "album": {
              "kind": "album",
              "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
              "title": "Release",
              "artist_name": "Artist",
              "requested": false,
              "in_library": false,
              "local_id": "untrusted",
              "cover_url": "https://outside.invalid/test"
            },
            "reason": "Missing",
            "held": [
              {
                "title": "Earlier"
              }
            ]
          }
        ]
      }
    },
    {
      "content": {
        "shape": "new_releases",
        "new_releases": {
          "releases": [
            {
              "album": {
                "kind": "album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "title": "Release",
                "artist_name": "Artist",
                "requested": false,
                "in_library": false,
                "local_id": "untrusted",
                "cover_url": "https://outside.invalid/test"
              },
              "secondary_kind": "Live"
            }
          ]
        }
      }
    },
    {
      "content": {
        "shape": "shelf",
        "shelf": {
          "title": "External",
          "source": "external",
          "type": "tracks",
          "items": [
            {
              "kind": "track",
              "title": "Song",
              "artist_name": "Artist",
              "album_name": "Album",
              "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
              "local_album_id": "album"
            }
          ]
        }
      }
    },
    {
      "content": {
        "shape": "future"
      }
    }
  ]
}
"""
    private val sameTitle = """{"items":[{"id":"wrong","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":"cba987654321-4321-4321-4321-87654321"}],"next":"1"}"""
    private val wrongAlbum = """{"items":[{"id":"other","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"other","recording_mbid":"12345678-1234-1234-1234-123456789abc"}],"next":"2"}"""
    private val correct = """{"items":[{"id":"file","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":"12345678-1234-1234-1234-123456789abc"}],"next":null}"""
    private val missing = """{"items":[{"id":"wrong","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":""}],"next":null}"""
    private val releases = """{"items":[{"album":{"kind":"album","musicbrainz_id":"12345678-1234-1234-1234-123456789abc","title":"Release","artist_name":"Artist","requested":false,"in_library":false,"local_id":"untrusted","cover_url":"https://outside.invalid/test"},"reason":"Tour"}],"next_cursor":"A+/B","total":2}"""
    private val last = """{"items":[{"album":{"kind":"album","musicbrainz_id":"12345678-1234-1234-1234-123456789abc","title":"Release","artist_name":"Artist","requested":false,"in_library":true,"local_id":"saved","cover_url":"https://outside.invalid/test"}}],"next_cursor":null,"total":2}"""

    @Test fun oneRequestSeparatesStationContextAndDoesNotAssumeOwnership() = runBlocking {
        val session = client(guideDocument)
        val page = BrowseSource(Destination.Discover).load(session, HomeLayout.restore())
        val pick = page.picks.single()
        assertEquals(Kind.Radio, pick.pin.kind)
        assertEquals(listOf("group:12345678-1234-1234-1234-123456789abc"), pick.art.parts)
        val station = page.guides.first()
        assertEquals(pick.pin, station.station)
        assertEquals("Station", station.title)
        assertEquals("Based on your listens", station.notice)
        assertEquals(4, station.items.size)
        assertEquals("Artist", station.items.last().artist?.name)
        assertEquals(Kind.Genre, station.items[2].local?.kind)
        assertTrue(station.items[1].canPlay)
        assertNull(station.items.first().album?.albumID)
        assertTrue(station.items.first().album!!.sample.requestable)
        assertEquals("Missing · You have Earlier", page.guides[1].items.single().note)
        assertTrue(page.guides[2].releases)
        val remote = page.guides.last().items.single()
        assertFalse(remote.canPlay)
        assertEquals(CatalogKind.Track, remote.trackPreview?.kind)
        assertNull(session.guideTrack(remote))
        assertEquals(1, calls.size)
    }

    @Test fun batchUsesAlbumOnceAndSkipsAmbiguousAndRemoteTracks() = runBlocking {
        val first = correct.replace("null", "\"more\"")
        val second = correct.replace("\"file\"", "\"copy\"")
        val session = client(guideDocument, correct, first, second)
        val guides = BrowseSource(Destination.Discover).load(session, HomeLayout.restore()).guides
        val item = guides.first().items[1]
        val remote = guides.last().items.single()
        assertTrue(GuideBatch.choices(listOf(remote, item)).isEmpty())
        val other = ExploreItem("Other", "", local = item.local, song = GuideSong("", "", "514914c2-19cb-4909-930b-c271b6d672af"))
        val batch = GuideBatch.choices(listOf(item, remote, other, item)).single()
        assertEquals(3, batch.count)
        assertEquals(listOf(25, 1), GuideBatch.choices(List(26) { item }).map { it.count })
        val pages = GuideBatch.choices(List(26) { item })
        assertEquals("ライブラリで曲を探す · 26", pages.last().label(AppLanguage.ja))
        assertEquals("Trouver des titres en bibliothèque · 1–25", pages.first().label(AppLanguage.fr))
        for (state in DeckRefresh.entries) assertFalse(state.label(AppLanguage.en) == state.label(AppLanguage.ja))
        assertEquals(1, calls.size)
        assertEquals(listOf("file", "file"), batch.resolve(session).map { it.id })
        assertEquals(2, calls.size)
        assertTrue(batch.resolve(session).isEmpty())
        assertEquals(4, calls.size)
    }

    @Test fun batchPropagatesCancellation() = runBlocking {
        val session = DroppedNeedle("https://example.test/dn", "client", { _, _ ->
            throw kotlinx.coroutines.CancellationException()
        }, { 0L }, {}).Session("token", "TV")
        val song = ExploreItem("Track", "", song = GuideSong("", "", "514914c2-19cb-4909-930b-c271b6d672af"))
        try {
            GuideBatch.choices(listOf(song, song)).single().resolve(session)
            fail("Cancelled resolution must not return a queue")
        } catch (_: kotlinx.coroutines.CancellationException) { }
    }

    @Test fun playbackUsesExactRecordingAndAlbumEvenOnLaterPage() = runBlocking {
        val session = client(guideDocument, sameTitle, wrongAlbum, correct, missing)
        val track = BrowseSource(Destination.Discover).load(session, HomeLayout.restore()).guides.first().items[1]
        assertEquals("file", session.guideTrack(track)?.id)
        assertEquals("album", calls.last().url.queryParameter("album_id"))
        assertEquals("2", calls.last().url.queryParameter("after"))
        assertNull(session.guideTrack(track))
    }

    @Test fun newReleasesKeepFirstIdentityAcrossPagesAndBack() = runBlocking {
        val group = "12345678-1234-1234-1234-123456789abc"
        val row = """{"album":{"kind":"album","title":"Release","in_library":true,"local_id":"a"}}"""
        val page = """{"items":[{"album":{"title":"Release","musicbrainz_id":"$group","in_library":true,"local_id":"saved"}},$row,$row],"next_cursor":"B","total":7}"""
        val session = client(releases, page, releases, last, page)
        val start = listOf(GuideCursor(""))
        val second = start + requireNotNull(session.artistReleases(start).nextPage)
        val middle = session.artistReleases(second)
        assertEquals("a", middle.items.single().album?.albumID)
        val third = second + requireNotNull(middle.nextPage)
        assertTrue(runCatching { session.artistReleases(third) }.isFailure)
        assertTrue(session.artistReleases(third).items.isEmpty())
        assertEquals("a", session.artistReleases(second).items.single().album?.albumID)
    }

    @Test fun newReleasesRespectProxyCursorAndRejectStalePages() = runBlocking {
        val session = client(releases, last, releases)
        val first = session.artistReleases()
        assertEquals("Tour", first.items.single().note)
        val end = session.artistReleases(first.cursor)
        assertEquals("/dn/api/v3/discover/new-releases", calls.last().url.encodedPath)
        assertEquals("A+/B", calls.last().url.queryParameter("cursor"))
        assertNull(end.cursor)
        assertEquals("saved", end.items.single().album?.albumID)
        assertTrue(runCatching { session.artistReleases(first.cursor) }.isFailure)
    }
}
