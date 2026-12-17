package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class EarlierPinsTest {
    @Test fun catalogPinsNeedOneExactLocalMatchAndKeepExplicitEditions() {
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
        assertEquals(4, EarlierPins.review(raw, empty).skipped)
        val one = EarlierPins.review(raw, empty, downloads = listOf(track, track.copy(id = "another")))
        assertEquals(listOf("album", "artist", "specific"), one.pins.map { it.id })
        assertEquals(2, one.skipped)
        assertEquals(id, one.pins.first().seed?.album)
        val draft = HomeLayout.restore(listOf(track.pin()))
        val again = EarlierPins.review(raw, one.addingTo(draft))
        assertEquals(3, again.existing)
        assertTrue(again.pins.isEmpty())
        val conflict = EarlierPins.review(raw, draft, downloads = listOf(track.copy(albumId = "other"), track))
        assertEquals(listOf("artist", "specific"), conflict.pins.map { it.id })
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
