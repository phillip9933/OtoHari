package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EarlierPinsTest {
    @Test fun catalogPinsPreferExplicitEditionsThenOneExactLocalMatch() {
        val raw = """
{"mixes":[],"pins":[
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"AB000000-0000-0000-0000-000000000001","title":"Record"},
{"kind":"artist","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","title":"Artist"},
{"kind":"album","id":"mismatch","mbid":"ab000000-0000-0000-0000-000000000001","title":"Record"},
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","localId":"../bad","title":"Unsafe"},
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","localId":"specific","title":"Chosen edition"}]}
        """
        val id = "ab000000-0000-0000-0000-000000000001"
        val track = Track("file", "Song", "Artist", "Record", "album", artistId = "artist",
            albumArtistId = "other", seed = RadioSeed(id, id, null, null))
        val empty = HomeLayout.restore()
        val catalog = EarlierPins.review(raw, empty)
        assertEquals(2, catalog.skipped)
        assertEquals(listOf(Kind.CatalogAlbum, Kind.CatalogArtist, Kind.Album), catalog.pins.map { it.kind })
        assertEquals(listOf(id, id, "specific"), catalog.pins.map { it.id })
        val restored = catalog.addingTo(empty)
        assertEquals(catalog.pins, restored.pins)
        assertEquals(3, EarlierPins.review(raw, restored).existing)
        val one = EarlierPins.review(raw, empty, downloads = listOf(track, track.copy(id = "another")))
        assertEquals(listOf("album", "artist", "specific"), one.pins.map { it.id })
        assertEquals(2, one.skipped)
        assertEquals(id, one.pins.first().seed?.album)
        val draft = HomeLayout.restore(listOf(track.pin()))
        val again = EarlierPins.review(raw, one.addingTo(draft))
        assertEquals(3, again.existing)
        assertTrue(again.pins.isEmpty())
        val conflict = EarlierPins.review(raw, draft, downloads = listOf(track.copy(albumId = "other"), track))
        assertEquals(listOf(id, "artist", "specific"), conflict.pins.map { it.id })
        assertEquals(Kind.CatalogAlbum, conflict.pins.first().kind)
    }

    @Test fun catalogPinsResolveFromLaterAcceptedTrackInSameReview() {
        val raw = """
{"mixes":[],"pins":[
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","title":"Record"},
{"kind":"artist","id":"ab000000-0000-0000-0000-000000000002","mbid":"ab000000-0000-0000-0000-000000000002","title":"Band"},
{"kind":"track","id":"broken","title":"Invalid","localId":"wrong","mbid":"ab000000-0000-0000-0000-000000000001","track":{"id":"different"}},
{"kind":"track","id":"file","title":"Song","localId":"album","mbid":"ab000000-0000-0000-0000-000000000001","track":{"id":"file","artistId":"artist","artistMbid":"ab000000-0000-0000-0000-000000000002"}},
{"kind":"track","id":"file","title":"Duplicate","localId":"wrong","mbid":"ab000000-0000-0000-0000-000000000001"}]}
        """
        val empty = HomeLayout.restore()
        val review = EarlierPins.review(raw, empty)
        assertEquals(listOf("album", "artist", "file"), review.pins.map { it.id })
        assertEquals(1, review.skipped)
        assertEquals(1, review.existing)
        assertTrue(EarlierPins.review(raw, review.addingTo(empty)).pins.isEmpty())
        val song = review.pins.last().track()
        val alternate = song.copy(id = "another", albumId = "other")
        val conflict = EarlierPins.review(raw, empty, downloads = listOf(alternate))
        assertEquals(Kind.CatalogAlbum, conflict.pins.first().kind)
        assertEquals(listOf("artist", "file"), conflict.pins.drop(1).map { it.id })
        val edited = HomeLayout.restore(listOf(song.copy(albumId = "newer").pin()))
        assertEquals(listOf("newer", "artist"), EarlierPins.review(raw, edited).pins.map { it.id })
    }

    @Test fun catalogPinsPersistOnlyStableIdentityAndDisplayText() {
        val id = "ab000000-0000-0000-0000-000000000001"
        val album = CatalogItem(CatalogKind.Album, "Record", "Artist", "transient", true, id.uppercase(), true, 71).homePin!!
        val artist = CatalogArtist(id, "Artist", "Credit", null).homePin
        val local = Pin(Kind.Artist, id, "Local artist")
        assertSame(local, CatalogArtist(id, "Artist", "", local).homePin)
        assertNull(CatalogItem(CatalogKind.Track, "Song", "Artist", "", false, id).homePin)
        assertNull(CatalogItem(CatalogKind.Album, "Record", "Artist", "", false, "../album").homePin)
        val encoded = Pins.encode(listOf(album, artist, local, album))
        assertFalse(encoded.contains("transient"))
        val pins = Pins.decode(encoded)
        assertEquals(listOf(album, artist, local), pins)
        assertEquals(listOf("group:$id", "artist:$id", null), pins.map { it.catalogTile })
        assertEquals(artist, pins[1].catalogArtist!!.homePin)
        val item = pins.first().catalogAlbum!!
        assertEquals(album, item.homePin)
        assertFalse(item.requested)
        assertFalse(item.requestable)
        assertNull(item.heldID)
        assertTrue(runCatching { Pins.decode(encoded.replace(id, "../album")) }.isFailure)
        assertTrue(runCatching { album.copy(title = " ") }.isFailure)
    }

    @Test fun catalogShortcutsStayOutOfLibraryPlaybackAndQueueContinuation() = runBlocking {
        val id = "ab000000-0000-0000-0000-000000000001"
        val album = Pin(Kind.CatalogAlbum, id, "Record", "Artist")
        val artist = Pin(Kind.CatalogArtist, id, "Artist")
        val song = Track("file", "Song", "Artist", "Record", "album")
        val layout = HomeLayout.restore(listOf(album, artist, song.pin()))
        val session = DroppedNeedle("https://music.example/dn", "client", { _, _ -> error("Unexpected request") },
            { 0L }, {}).Session("token", "TV")
        val interactive = QuickMusic.Pins.load(session, layout, includeSamples = true)
        assertEquals(album, interactive[0].sample?.homePin)
        assertNotNull(interactive[1].folder)
        assertEquals(artist, interactive[1].homePin)
        assertEquals(song, QuickMusic.Pins.load(session, layout).single().selection?.song)
        for (pin in listOf(album, artist)) {
            assertNull(layout.playbackPlan(pin))
            assertNull(DownloadCollection.from(pin))
            assertTrue(runCatching { session.open(pin) }.exceptionOrNull() is IllegalArgumentException)
            val next = Continuation("cursor", false, false, pin)
            assertTrue(runCatching { QueueSnapshot(listOf(song), 0, 0, 0, next).encode() }.isFailure)
        }
    }

    @Test fun offlineCatalogPinsUseOnlyMatchingMusicBrainzCredits() {
        val id = "ab000000-0000-0000-0000-000000000001"
        val album = Pin(Kind.CatalogAlbum, id, "Record", "Artist")
        val artist = Pin(Kind.CatalogArtist, id, "Artist")
        val layout = HomeLayout.restore(listOf(album, artist))
        val unrelated = Track("other", "Song", "Artist", "Record", id, artistId = id)
        val second = unrelated.copy(id = "second", trackNumber = 2, seed = RadioSeed(null, id, null, null))
        val first = unrelated.copy(id = "first", trackNumber = 1, seed = RadioSeed(id, id.uppercase(), null, null))
        val library = DownloadedLibrary(listOf(second, unrelated, first), null, FeedbackLedger())
        val row = library.home(layout).single { it.key == ShelfDisplay.PINS }
        assertEquals(listOf(first, second), row.playbackPin(0)?.tracks)
        assertEquals(listOf(first), row.playbackPin(1)?.tracks)
    }

    private val source = """
{"pins":[
{"kind":"genre","id":"R&B/Soul","title":"Soul"},
{"kind":"playlist","id":"p","title":"Old name"},
{"kind":"track","id":"t","title":"Song","artist":"Name","track":{"id":"t","duration":74,"streamUrl":"https://private/path"}},
{"kind":"track","id":"bad","title":"Wrong","track":{"id":"other"}},
{"kind":"album","id":"catalog","localId":"local","title":"Album","art":"private"},
{"kind":"artist","id":"catalog","title":"No local artist"},
{"kind":"mix","id":"ab000000-0000-0000-0000-000000000001","title":"Old mix"},
{"kind":"station","stationType":"genre","id":"Jazz","title":"Jazz"},
{"kind":"dn-smart","id":"s","title":"Server list"},
{"kind":"smart","id":"s","title":"Local list"},
{"kind":"track","id":"t","title":"Second"},
{"kind":"playlist","id":"../p","title":"Unsafe"}],
"mixes":[{"id":"ab000000-0000-0000-0000-000000000001","title":"Road","mode":"artists",
"seeds":[{"id":"ab000000-0000-0000-0000-000000000002","title":"Name","artist":"Name","artistMbid":"ab000000-0000-0000-0000-000000000002"}]},
{"id":"bad","mode":"unknown"}],
"lastTracks":{"[\"station\",\"genre\",\"Jazz\"]":[{"id":"b"},{"id":"https://private/file"},{"id":"b"},{"id":"a"}],"[\"mix\",\"\",\"ab000000-0000-0000-0000-000000000001\"]":[{"id":"t"},{"id":"t"},{"id":"."},{"id":"b"}]}}
    """.trimIndent()

    @Test fun orderedAdditionsNeverCopyLinksOrReplaceNativePins() {
        val draft = HomeLayout.restore(listOf(Pin(Kind.Playlist, "p", "Edited")), recent = false)
        val review = EarlierPins.review(source, draft)
        assertEquals(5, review.skipped)
        assertEquals(2, review.existing)
        assertEquals(listOf("Soul","Song","Album","Road","Jazz","Server list"), review.pins.map { it.title })
        assertEquals("local", review.pins[2].id)
        assertEquals(74.0, review.pins[1].durationSeconds!!, 0.0)
        assertEquals(listOf("t","b"), review.mixes.single().lastPlan)
        assertEquals(listOf("b", "b", "a"), review.pins[4].lastBatch)
        val result = review.addingTo(draft)
        assertFalse(result.recent)
        assertEquals("Edited", result.pins.first().title)
        assertEquals(1, draft.pins.size)
        assertFalse(Pins.encode(result.pins).contains("private"))
        val again = EarlierPins.review(source, result)
        assertTrue(again.pins.isEmpty() && again.mixes.isEmpty())
    }

    @Test fun currentMixTitleAndOfflinePlanWin() {
        val mix = EarlierPins.review(source, HomeLayout.restore()).mixes.single()
        val draft = HomeLayout.restore(mixes = listOf(mix.copy(title = "New", lastPlan = listOf("x"))))
        val result = EarlierPins.review(source, draft).addingTo(draft)
        assertEquals(draft.mixes, result.mixes)
        assertEquals("New", result.pins.single { it.kind == Kind.CustomMix }.title)
    }

    private val earlier = """{"pins":[{"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Old"}],"mixes":[],
"smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001","name":"Party","limit":25,"sort":"date_added","order":"desc",
"rules":{"match":"all","rules":[{"field":"favorite","op":"is","value":false},{"field":"rating","op":"is","value":4},
{"field":"year","op":"atLeast","value":1990},{"field":"format","op":"isNot","value":["MP3","aac"]},
{"match":"any","rules":[{"field":"genre","op":"is","value":"Rock"},{"field":"genre","op":"is","value":"Jazz"}]}]}},
{"id":"smart-ab000000-0000-0000-0000-000000000002","name":"Old plays","limit":10000,"sort":"title","order":"asc",
"rules":{"match":"any","rules":[{"field":"plays","op":"is","value":0},{"field":"lastPlayed","op":"olderThan","value":60}]}}]}"""

    @Test fun restoredBrowseFiltersKeepNestedAlternativesInsideRatingAndSurviveRestart() {
        val raw = """
{"mixes":[],"pins":[{"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Night"}],
"smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001","name":"Night","limit":25,"sort":"date_added","order":"desc",
"rules":{"match":"all","rules":[{"field":"rating","op":"atLeast","value":4},
{"match":"any","rules":[{"field":"artist","op":"is","value":"Satie"},{"field":"artist","op":"is","value":"Debussy"},
{"match":"all","rules":[{"field":"title","op":"contains","value":"Nocturne"},{"field":"album","op":"isNot","value":"Live"},
{"field":"year","op":"atLeast","value":1999}]}]}]}}]}
        """
        val empty = HomeLayout.restore()
        val saved = EarlierPins.review(raw, empty).addingPlaylistsTo(empty)
        val list = saved.smart.single()
        assertEquals(list.pin, saved.pins.single())
        assertEquals(saved.smart, DeviceList.decode(DeviceList.encode(saved.smart)))
        assertEquals(4, list.rules.filter.rating)
        val artists = list.rules.groups.single()
        assertTrue(artists.any)
        assertEquals("Satie", artists.extras[Condition.ArtistIs])
        assertEquals("Debussy", artists.groups.first().extras[Condition.ArtistIs])
        val alternate = artists.groups.last()
        assertFalse(alternate.any)
        assertEquals(mapOf(Condition.NameContains to "Nocturne", Condition.AlbumNot to "Live",
            Condition.From to "1999"), alternate.extras)
        val merge = SmartMerge(DeviceList.decode(DeviceList.encode(saved.smart)).single().rules)
        assertEquals("4", merge.main.params["rating"])
        assertEquals("date_added", merge.main.params["sort"])
        fun matches(artist: String, title: String, album: String, year: Int) = merge.matches(
            org.json.JSONObject().put("id", "song").put("artist_name", artist).put("title", title)
                .put("album_title", album).put("year", year), null, 0.0)
        assertTrue(matches("Debussy", "Clair de lune", "Live", 1980))
        assertTrue(matches("Chopin", "Nocturne in C", "Piano", 1999))
        assertFalse(matches("Chopin", "Nocturne in C", "Live", 2000))
        assertFalse(matches("Chopin", "Nocturne in C", "Piano", 1998))
        assertFalse(matches("Chopin", "Waltz", "Nocturne", 2000))
        val invalid = raw.replace("contains", "startsWith")
        assertTrue(EarlierPins.review(invalid, empty).addingPlaylistsTo(empty).pins.isEmpty())
    }

    @Test fun localSmartListsRestoreWithTheirPinsOnlyAfterReview() {
        val empty = HomeLayout.restore()
        val review = EarlierPins.review(earlier, empty)
        assertEquals(0, review.skipped)
        assertTrue(empty.smart.isEmpty())
        val saved = review.addingTo(empty)
        assertEquals(listOf("Party", "Old plays"), saved.smart.map { it.title })
        assertEquals(saved.smart.first().pin, saved.pins.single())
        assertEquals(saved.smart, DeviceList.decode(DeviceList.encode(saved.smart)))
        val rules = saved.smart.first().rules
        assertEquals(25, rules.limit)
        assertEquals(TrackSort.Added, rules.filter.sort)
        assertTrue(rules.filter.descending)
        assertEquals(mapOf(Condition.NotFavorite to "true", Condition.ExactRating to "4",
            Condition.From to "1990", Condition.Without to "mp3,aac"), rules.extras)
        val genres = rules.groups.single()
        assertTrue(genres.any)
        assertEquals("Rock", genres.extras[Condition.Genre])
        assertEquals("Jazz", genres.groups.single().extras[Condition.Genre])
        assertEquals(mapOf(Condition.Plays to "0", Condition.Older to "60"), saved.smart.last().rules.extras)
        val edited = saved.smart.first().copy(title = "My edits")
        val merged = EarlierPins.review(earlier, empty.saveSmart(edited)).addingTo(empty.saveSmart(edited))
        assertEquals(edited.pin, merged.pins.single())
        assertEquals(3, EarlierPins.review(earlier, saved).existing)
        assertTrue(EarlierPins.review(earlier, empty, allowSmart = false).addingTo(empty).pins.isEmpty())
    }

    @Test fun neverDropUnsupportedConditionsOrImportTheirPins() {
        for (bad in listOf(earlier.replace("Jazz", ""), earlier.replace("atLeast", "future"),
            earlier.replace("1990", "true"), earlier.replace("isNot", "isNot\",\"newField\":\"future"),
            earlier.replace("date_added", "random"), earlier.replace(":25,", ":0,"))) {
            val review = EarlierPins.review(bad, HomeLayout.restore())
            assertEquals("Old plays", review.smart.single().title)
            assertTrue(review.pins.isEmpty())
            assertEquals(2, review.skipped)
        }
    }

    @Test fun invalidStoreIsNotAnEmptyImport() {
        for (raw in listOf("{}", "null", "[", " ".repeat(2097153))) {
            assertTrue(runCatching { EarlierPins.review(raw, HomeLayout.restore()) }.isFailure)
        }
    }

    @Test fun manualRecoveryOnlyTakesSelectedPlaylistAndItsDefinition() {
        val empty = HomeLayout.restore()
        val raw = earlier.replaceFirst("[{", """[{"kind":"playlist","id":"other","title":"Removed"},{""")
        val review = EarlierPins.review(raw, empty)
        assertEquals(listOf("Removed", "Party"), review.playlistPins.map { it.title })
        val local = review.addingPlaylistsTo(empty, only = review.playlistPins.last())
        assertEquals(listOf("Party"), local.smart.map { it.title })
        assertEquals(listOf(local.smart.single().pin), local.pins)
        val server = review.addingPlaylistsTo(empty, only = review.playlistPins.first())
        assertTrue(server.smart.isEmpty())
        assertEquals(listOf("Removed"), server.pins.map { it.title })
    }

    @Test fun automaticRecoveryOnlyAddsPlaylistPinsAndReferencedExactDefinitions() {
        val draft = HomeLayout.restore(listOf(Pin(Kind.Playlist, "p", "New title")), recent = false)
        val first = EarlierPins.review(source, draft).addingPlaylistsTo(draft)
        assertEquals(listOf("New title", "Server list"), first.pins.map { it.title })
        assertTrue(first.mixes.isEmpty())
        assertFalse(first.recent)
        val merged = EarlierPins.review(earlier, first).addingPlaylistsTo(first)
        assertEquals(listOf("Party"), merged.smart.map { it.title })
        assertEquals(merged.smart.single().pin, merged.pins.last())
        val edited = merged.smart.single().copy(title = "My rules")
        val existing = draft.saveSmart(edited)
        val after = EarlierPins.review(earlier, existing).addingPlaylistsTo(existing)
        assertEquals(listOf(edited), after.smart)
        assertEquals(edited.pin, after.pins.last())
        val unsupported = EarlierPins.review(earlier.replace("atLeast", "future"), draft).addingPlaylistsTo(draft)
        assertTrue(unsupported.smart.isEmpty())
        assertEquals(draft.pins, unsupported.pins)
    }
}
