package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoverAnswersTest {
    private val group = "11111111-1111-4111-8111-111111111111"
    private val artist = "22222222-2222-4222-8222-222222222222"
    private val week = """{"status":"ready","set":{"picks":[{"state":"open","album":{"title":"New","artist_name":"Band",
        "artist_id":"$artist","musicbrainz_id":"$group","in_library":false,"requested":false}}]}}"""
    private val row = """{"target":"artist","target_mbid":"$artist","kind":"not_artist","created_at":99,
        "artist_name":"Band","release_name":"New","artist_mbid":"$artist","release_group_mbid":"$group"}"""
    private val list = """{"items":[$row]}"""
    private val calls = mutableListOf<Request>()
    private fun session(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari-tv",
        { request, _ ->
            val text = responses[calls.size]
            calls += request
            val status = when {
                text == "deleted" -> 204
                text == "unavailable" -> 404
                text == "unlinked" -> 400
                text.startsWith("{\"success\":") -> 202
                else -> 200
            }
            Reply(status, text.toByteArray())
        }, { 0 }, {}).Session("test", "TV")

    private val card = """{"title":"New","artist_name":"Band","artist_id":"$artist","musicbrainz_id":"$group","in_library":false}"""
    private val deck = """{"queue_id":"session","items":[$card]}"""
    private val ignored = """{"items":[{"release_group_mbid":"$group","artist_mbid":"$artist","artist_name":"Band","release_name":"New","ignored_at":99}]}"""
    private val none = """{"items":[]}"""
    private fun top(album: String = card, key: String = "top_picks") = discoverGuides(JSONObject(
        """{"sections":[{"key":"$key","content":{"shape":"picks","picks":{"items":[{"album":$album,"reasons":["From your jazz shelf"]}]}}}]}"""
    )).single().items.single()

    @Test fun topPickCardsPreserveValidMatchAndOnlyOfferMissingAlbums() {
        fun preview(score: String, owned: Boolean = false, artist: String = "Band", local: String = ""): DiscoveryCard {
            val album = """{"title":"New","artist_name":"$artist","musicbrainz_id":"$group","in_library":$owned,"local_id":"$local"}"""
            return discoverGuides(JSONObject("""{"sections":[{"key":"top_picks","content":{"shape":"picks",
                "picks":{"items":[{"album":$album,"match_pct":$score,"reasons":["Jazz"]}]}}}]}"""))
                .single().preview(1).cards.single()
        }
        assertEquals("94% match · Jazz", preview("94").matchNote)
        assertEquals("New", preview("94").sample?.title)
        assertNull(preview("100", owned = true).sample)
        assertNull(preview("38", local = "partial").sample)
        assertNull(preview("0", artist = "").sample)
        for (bad in listOf("true", "null", "-1", "101", "1.5", "\"40\"")) assertEquals("Jazz", preview(bad).matchNote)
    }

    @Test fun topPicksUseAccountFeedbackAndRequireRealIdentities() = runBlocking {
        val api = session(none, none, row)
        assertNull(top(key = "other").recommendation)
        assertNull(top(card.replace(group, "local")).recommendation)
        assertEquals("From your jazz shelf", top().note)
        val review = api.reviewRecommendation(requireNotNull(top().recommendation))
        assertEquals(listOf(PickAction.Known, PickAction.NotNow, PickAction.Artist, PickAction.Pass), review.actions)
        assertEquals("Answer saved", api.answerRecommendation(review, PickAction.Artist))
        assertEquals("top_picks", sent().getString("made_from"))
        assertEquals(artist, sent().getString("artist_mbid"))
        assertEquals("/dn/api/v3/discover/feedback", calls.last().url.encodedPath)
    }

    @Test fun oldDeckOnlyOffersAlbumPassAndUndoChecksTheSavedVersion() = runBlocking {
        val api = session(deck, "unavailable", none, "unavailable", none, "deleted",
            "unavailable", "unavailable", ignored, "unavailable",
            "unavailable", ignored.replace("99", "100"), "unavailable", ignored, "deleted")
        val item = api.boardGuides(JSONObject("""{"discover_queue_enabled":true}"""), true).single().items.single()
        val review = api.reviewRecommendation(requireNotNull(item.recommendation))
        assertEquals(listOf(PickAction.Pass), review.actions)
        assertTrue(runCatching { api.answerRecommendation(review, PickAction.Artist) }.isFailure)
        assertEquals("Album hidden", api.answerRecommendation(review, PickAction.Pass))
        assertEquals("/dn/api/v3/discover/queue/ignore", calls.last().url.encodedPath)
        assertEquals(setOf("artist_name", "artist_mbid", "release_name", "release_group_mbid"), sent().keySet())
        assertEquals(group, sent().getString("release_group_mbid"))
        val answer = requireNotNull(api.discoverChoices().items.single().answer)
        assertTrue(runCatching { api.undoAnswer(answer) }.exceptionOrNull() is AnswerChanged)
        api.undoAnswer(answer)
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/discover/queue/ignored/$group", calls.last().url.encodedPath)
    }

    @Test fun reviewRefusesChangedAnswersAndServerCapability() = runBlocking {
        val api = session(none, list, "unavailable", none, none, "unavailable", none)
        val pick = requireNotNull(top().recommendation)
        val review = api.reviewRecommendation(pick)
        assertTrue(runCatching { api.answerRecommendation(review, PickAction.Pass) }.exceptionOrNull() is AnswerChanged)
        val old = api.reviewRecommendation(pick)
        assertTrue(runCatching { api.answerRecommendation(old, PickAction.Pass) }.exceptionOrNull() is AnswerChanged)
        assertTrue(api.reviewRecommendation(requireNotNull(top(card.replace(artist, "unknown")).recommendation)).actions.isEmpty())
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun failedWriteNeverFallsBackToLegacyIgnore() = runBlocking {
        val api = session(none, none, "unavailable")
        val review = api.reviewRecommendation(requireNotNull(top(card.replace(artist, "unknown")).recommendation))
        assertFalse(PickAction.Artist in review.actions)
        assertTrue(runCatching { api.answerRecommendation(review, PickAction.Pass) }.isFailure)
        assertEquals(3, calls.size)
        assertEquals("POST", calls.last().method)
        assertFalse(sent().has("artist_mbid"))
    }

    @Test fun cachedGuidesRespectWebFeedbackWithoutBlockingUnrelatedRows() = runBlocking {
        val api = session(list, "unavailable", ignored, none, "broken")
        val ordinary = top(key = "other")
        val guide = DiscoverGuide("Mixed", listOf(top(), ordinary))
        assertEquals(listOf(ordinary), api.guidePage(DiscoverGuide("Chart", listOf(ordinary))).items)
        assertTrue(calls.isEmpty())
        assertEquals(listOf(ordinary), api.guidePage(guide).items)
        assertEquals(listOf(ordinary), api.guidePage(guide).items)
        assertEquals(2, api.guidePage(guide).items.size)
        val partial = api.guidePage(guide)
        assertEquals(2, partial.items.size)
        assertTrue(partial.notice.contains("previous answers"))
        assertEquals(5, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun recommendationEvidenceMustIdentifyThisAlbum() = runBlocking {
        val evidence = """{"release_group_mbid":"$group","reason":{"line":"Because"},"seeds":[{"artist_mbid":"$artist","name":"Seed"}]}"""
        val api = session(evidence, evidence.replace(group, artist))
        val pick = requireNotNull(top().recommendation)
        val reason = api.pickReason(pick)
        assertEquals("/dn/api/v3/discover/picks/$group/why", calls.single().url.encodedPath)
        assertEquals(artist, reason.seeds.single().id)
        assertTrue(reason.text.contains("Because"))
        assertTrue(runCatching { api.pickReason(pick) }.isFailure)
    }

    @Test fun deckRefreshJoinsWebBuildAndNeverReplacesANewerDeck() = runBlocking {
        val newer = """{"status":"ready","queue_id":"new"}"""
        val api = session(deck, """{"status":"building"}""", newer, newer)
        val guide = api.boardGuides(JSONObject("""{"discover_queue_enabled":true}"""), true).single()
        var polls = 0
        assertEquals(DeckRefresh.Ready, api.refreshDeck(guide) { polls++ })
        assertEquals(DeckRefresh.Ready, api.refreshDeck(guide) { polls++ })
        assertEquals(1, polls)
        val modern = api.boardGuides(JSONObject("""{"weekly_set_enabled":true}"""), true).single()
        assertFalse(modern.canRefreshDeck)
        assertTrue(runCatching { api.refreshDeck(modern) }.isFailure)
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun deckRefreshPostsOnceAndHasBoundedPolling() = runBlocking {
        val same = """{"status":"ready","queue_id":"session"}"""
        val api = session(deck, same, """{"action":"started","status":"building"}""",
            *Array(12) { """{"status":"building"}""" }, same, """{"action":"disabled","status":"idle"}""")
        val guide = api.boardGuides(JSONObject("""{"discover_queue_enabled":true}"""), true).single()
        var polls = 0
        assertEquals(DeckRefresh.Building, api.refreshDeck(guide) { polls++ })
        assertEquals(12, polls)
        val post = calls.single { it.method == "POST" }
        assertEquals("/dn/api/v3/discover/queue/generate", post.url.encodedPath)
        assertEquals("""{"force":true}""", Buffer().also { post.body!!.writeTo(it) }.readUtf8())
        assertTrue(calls.drop(3).all { it.url.encodedPath.endsWith("/queue/status") })
        assertEquals(DeckRefresh.Disabled, api.refreshDeck(guide) { polls++ })
        assertEquals(12, polls)
    }

    private fun sent() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())

    @Test fun sendsArtistAnswerThenRechecksBeforeUndo() = runBlocking {
        val api = session(week, """{"items":[]}""", row, list, list, "deleted")
        val album = api.weekly(WeeklyTab.Week).albums.single()
        assertEquals("Answer saved", api.decide(album, WeeklyTab.Week, PickAction.Artist))
        assertEquals("/dn/api/v3/discover/feedback", calls.last().url.encodedPath)
        assertEquals("not_artist", sent().getString("kind"))
        assertEquals("weekly_set", sent().getString("made_from"))
        assertEquals(artist, sent().getString("artist_mbid"))
        assertEquals(group, sent().getString("release_group_mbid"))
        val answer = api.discoverAnswers().single()
        assertEquals("Band", answer.title)
        api.undoAnswer(answer)
        assertEquals(listOf("GET","GET","POST","GET","GET","DELETE"), calls.map { it.method })
        assertEquals("/dn/api/v3/discover/feedback/artist/$artist", calls.last().url.encodedPath)
    }

    @Test fun skipsStaleUndoAndNeverOverwritesUnknownAnswersOrUnavailableHistory() = runBlocking {
        val api = session(week, list, list.replace("99", "100"), list.replace("not_artist","future"), "unavailable")
        val album = api.weekly(WeeklyTab.Week).albums.single()
        val answer = api.discoverAnswers().single()
        assertTrue(runCatching { api.undoAnswer(answer) }.exceptionOrNull() is AnswerChanged)
        assertTrue(runCatching { api.decide(album, WeeklyTab.Week, PickAction.Artist) }.exceptionOrNull() is AnswerChanged)
        assertTrue(runCatching { api.decide(album, WeeklyTab.Week, PickAction.Pass) }.isFailure)
        assertEquals(5, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun onlyRequestsEligibleAlbumsAndKeepsServerApprovalState() = runBlocking {
        val api = session(week, """{"success":true,"musicbrainz_id":"$group","status":"awaiting_approval","message":"OK"}""",
            week.replace("\"requested\":false","\"requested\":true"))
        val album = api.weekly(WeeklyTab.Week).albums.single()
        assertTrue(album.actions(WeeklyTab.Past).isEmpty())
        assertEquals("Awaiting approval", api.decide(album, WeeklyTab.Week, PickAction.Request))
        assertEquals("/dn/api/v3/requests/albums", calls.last().url.encodedPath)
        assertEquals("POST", calls.last().method)
        assertEquals(group, sent().getString("musicbrainz_id"))
        assertEquals(setOf("artist_mbid", "musicbrainz_id", "album", "artist", "made_from"), sent().keySet())
        val requested = api.weekly(WeeklyTab.Week).albums.single()
        assertFalse(PickAction.Request in requested.actions(WeeklyTab.Week))
        assertTrue(runCatching { api.decide(requested, WeeklyTab.Week, PickAction.Request) }.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun scopesActiveRequestsAndSeparatesReviewFromApproval() = runBlocking {
        val api = session("unavailable", """{"items":[
            {"request_kind":"track","track_title":"Track","album_title":"Record","artist_name":"Band",
             "status":"downloading","task_state":"downloading","progress":67.2},
            {"status":"pending","task_state":"awaiting_review"},
            {"status":"awaiting_approval","task_state":"downloading","progress":75},
            {"status":"pending","waiting_reason":"storage_full"},
            {"status":"downloading","progress":101}]}""")
        val page = api.requestActivity(RequestLane.Mine)
        assertEquals("/dn/api/v3/requests/active", calls.last().url.encodedPath)
        assertEquals("true", calls.last().url.queryParameter("mine_only"))
        assertEquals(RequestEntry("Track", "Band · Record", RequestStatus.Downloading, 67,
            media = RequestMedia(CatalogKind.Track, "Track", "Band", null, null, false)), page.items.first())
        assertEquals("Waiting for release selection", page.items[1].status)
        assertEquals("Awaiting approval", page.items[2].status)
        assertEquals("Waiting for storage space", page.items[3].status)
        assertTrue(page.items.drop(1).all { it.progress == null })
    }

    @Test fun historyFollowsServerPaginationAndRejectsMismatchedPages() = runBlocking {
        val page = """{"items":[{"status":"imported","album_title":"Record"}],"page":2,"total_pages":3}"""
        val api = session("unavailable", page, "unavailable", page)
        val past = api.requestActivity(RequestLane.History, 2)
        assertEquals("2", calls.last().url.queryParameter("page"))
        assertEquals("30", calls.last().url.queryParameter("page_size"))
        assertEquals(3, past.pages)
        assertEquals("Imported", past.items.single().status)
        assertTrue(runCatching { api.requestActivity(RequestLane.History, 3) }.isFailure)
        assertTrue(runCatching { api.requestActivity(RequestLane.Mine, 2) }.isFailure)
        assertEquals(4, calls.size)
    }

    private val listening = """{"now_playing_visibility":"track_hidden","scrobble_to_lastfm":false,
        "scrobble_to_listenbrainz":true,"auto_request_personal_mix":false,"auto_request_state":"none",
        "year_review_include_listens":true,"navidrome_handles_external_scrobbles":1,"future":"secret"}"""

    @Test fun discoverySourceDoesNotChangeScrobblingOrUnknownFields() = runBlocking {
        val first = JSONObject(listening).put("primary_music_source", "listenbrainz").toString()
        val next = JSONObject(first).put("primary_music_source", "lastfm").toString()
        val api = session(first, first, next, next, listening)
        val old = requireNotNull(api.listeningPreferences())
        assertEquals(DiscoverySource.ListenBrainz, old.source)
        val draft = old.copy(source = DiscoverySource.LastFM)
        api.saveListeningPreferences(old, draft)
        assertEquals(1, sent().length())
        assertEquals("lastfm", sent().getString("primary_music_source"))
        assertTrue(runCatching { api.saveListeningPreferences(old, draft) }.exceptionOrNull() is AnswerChanged)
        val legacy = requireNotNull(api.listeningPreferences())
        assertNull(legacy.source)
        assertTrue(runCatching { api.saveListeningPreferences(legacy, draft) }.isFailure)
        assertEquals(1, calls.count { it.method == "PUT" })
    }

    @Test fun albumFlamesPreserveAppearanceAndDetectWebEdits() = runBlocking {
        val old = """{"track_popularity_flames":"all","theme":"paper"}"""
        val next = old.replace("all", "standouts")
        val api = session("unavailable", old.replace("all", "future"), old, old, next, next, old, old)
        assertNull(api.albumFlameSetting())
        assertNull(api.albumFlameSetting())
        val original = requireNotNull(api.albumFlameSetting())
        api.saveAlbumFlameSetting(original, original)
        api.saveAlbumFlameSetting(original, AlbumFlameSetting.Standouts)
        assertEquals("/dn/api/v3/me/appearance", calls.last().url.encodedPath)
        assertEquals(1, sent().length())
        assertEquals("standouts", sent().getString("track_popularity_flames"))
        assertTrue(runCatching { api.saveAlbumFlameSetting(original, AlbumFlameSetting.Off) }.exceptionOrNull() is AnswerChanged)
        assertEquals(1, calls.count { it.method == "PUT" })
        assertTrue(runCatching { api.saveAlbumFlameSetting(original, AlbumFlameSetting.Off) }.isFailure)
    }

    @Test fun refreshIsIndependentAndOnlyAcknowledgesKnownResponses() = runBlocking {
        val api = session("""{"status":"started"}""", """{"status":"already_running"}""",
            "unlinked", "unavailable", """{"status":"unknown"}""")
        assertEquals(PersonalMixRefresh.Started, api.refreshPersonalMix())
        assertEquals(PersonalMixRefresh.Running, api.refreshPersonalMix())
        assertEquals(PersonalMixRefresh.Unlinked, api.refreshPersonalMix())
        assertEquals(PersonalMixRefresh.Unsupported, api.refreshPersonalMix())
        assertTrue(runCatching { api.refreshPersonalMix() }.isFailure)
        assertTrue(calls.all { it.method == "POST" && it.url.encodedPath == "/dn/api/v3/requests/personal-mix/refresh" })
    }

    @Test fun accountSaveOnlyWritesExplicitChanges() = runBlocking {
        val next = listening.replace("track_hidden", "offline").replace("mix\":false", "mix\":true").replace("none", "pending")
        val active = JSONObject(listening).put("scrobble_to_servers", true).toString()
        val api = session(active, listening, next)
        val old = requireNotNull(api.listeningPreferences())
        assertEquals(true, old.customScrobbling)
        assertEquals(PlayVisibility.Hidden, old.visibility)
        assertEquals(false, old.flags[ListeningOption.LastFM])
        assertEquals(true, old.flags[ListeningOption.Year])
        assertNull(old.flags[ListeningOption.Navidrome])
        api.saveListeningPreferences(old, old)
        assertEquals(1, calls.size)
        api.saveListeningPreferences(old, old.copy(visibility = PlayVisibility.Offline,
            flags = old.flags + (ListeningOption.Mix to true)))
        assertEquals("/dn/api/v3/me/scrobble-preferences", calls.last().url.encodedPath)
        assertEquals("PUT", calls.last().method)
        assertEquals(2, sent().length())
        assertEquals("offline", sent().getString("now_playing_visibility"))
        assertTrue(sent().getBoolean("auto_request_personal_mix"))
    }

    @Test fun accountSaveRejectsStaleOrUnavailableFieldsAndUnconfirmedReplies() = runBlocking {
        val api = session("unavailable", """{"now_playing_visibility":"unknown","scrobble_to_lastfm":"false"}""",
            listening, listening.replace("track_hidden", "full"), listening, listening)
        assertNull(api.listeningPreferences())
        assertNull(api.listeningPreferences())
        val old = requireNotNull(api.listeningPreferences())
        val draft = old.copy(visibility = PlayVisibility.Offline)
        assertTrue(runCatching { api.saveListeningPreferences(old,
            old.copy(flags = old.flags + (ListeningOption.Navidrome to true))) }.isFailure)
        assertTrue(runCatching { api.saveListeningPreferences(old, draft) }.exceptionOrNull() is AnswerChanged)
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(runCatching { api.saveListeningPreferences(old, draft) }.isFailure)
        assertEquals("PUT", calls.last().method)
    }

    private val tuning = """{"target":"$artist","kind":"less_from_seed","name":"Band","created_at":9}"""
    private val prefs = """{"set_day":"friday","depth":"next_door","app_playlists":true}"""

    @Test fun weeklyPreferencesRoundTripOnlyKnownFields() = runBlocking {
        val next = prefs.replace("friday", "monday").replace("next_door", "far_out")
        val api = session(prefs, prefs, next)
        val old = requireNotNull(api.discoverPreferences())
        api.saveDiscoverPreferences(old, old)
        assertEquals(1, calls.size)
        api.saveDiscoverPreferences(old, old.copy(day = SetDay.Monday, depth = PickDepth.Adventurous))
        assertEquals("PUT", calls.last().method)
        assertEquals("/dn/api/v3/discover/prefs", calls.last().url.encodedPath)
        val body = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals(3, body.length())
        assertEquals("monday", body.getString("set_day"))
        assertEquals("far_out", body.getString("depth"))
        assertTrue(body.getBoolean("app_playlists"))
    }

    @Test fun refuseStaleOrUnsupportedWeeklyPreferences() = runBlocking {
        val api = session(prefs, prefs.replace("friday", "tuesday"), prefs.dropLast(1) + ""","new":true}""",
            prefs.replace("next_door", "future"), "unavailable")
        val old = requireNotNull(api.discoverPreferences())
        repeat(2) {
            assertTrue(runCatching { api.saveDiscoverPreferences(old, old.copy(playlists = false)) }.exceptionOrNull() is AnswerChanged)
        }
        assertNull(api.discoverPreferences())
        assertNull(api.discoverPreferences())
        assertTrue(calls.all { it.method == "GET" })
    }

    private val tuned = """{"items":[$tuning]}"""
    private val seed = """{"artist_mbid":"$artist","name":"Band","plays":42,"imported_listens":4}"""
    private val taste = """{"updating":false,"groups":[{"anchor_name":"Band","share":0.6,"artists":[$seed,$seed]}]}"""

    private val fullTaste = """{"updating":false,"groups":[{"group_no":0,"anchor_artist_mbid":"$artist",
        "anchor_name":"Band","share":0.6,"artists":[$seed,{"name":"Other","artist_mbid":"$group"}]}]}"""
    private val groupedRow = """{"target":"$group","name":"Other","kind":"less_from_seed","created_at":12,
        "group_anchor_mbid":"$artist","group_label":"Band"}"""
    private val groupedRows = """{"items":[$groupedRow]}"""

    @Test fun groupUsesCurrentMembershipAndKeepsIndividualChoices() = runBlocking {
        val api = session(fullTaste, tuned, fullTaste, tuned, groupedRows, groupedRows, groupedRows, "deleted")
        val cluster = api.discoverTaste().groups.single()
        val before = api.tunings()
        assertEquals(setOf(group), cluster.eligible(before))
        api.tune(cluster, Influence.Less, before)
        assertEquals(0, sent().getInt("group_no"))
        assertFalse(sent().has("target"))
        val statement = api.tunings().statements().single()
        assertTrue(statement.single().grouped)
        api.undoStatement(statement)
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/discover/tunings/less_from_seed/$group", calls.last().url.encodedPath)
        assertEquals("true", calls.last().url.queryParameter("group"))
    }

    @Test fun reorderedGroupAndStaleUndoAreReadOnly() = runBlocking {
        val all = """{"items":[$groupedRow,${groupedRow.replace(group, artist)}]}"""
        val api = session(fullTaste, fullTaste.replace("group_no\":0", "group_no\":1"), all, groupedRows)
        val cluster = api.discoverTaste().groups.single()
        assertTrue(runCatching { api.tune(cluster, Influence.More, emptyList()) }.exceptionOrNull() is AnswerChanged)
        val groupRows = api.tunings().statements().single()
        assertEquals(2, groupRows.size)
        assertTrue(runCatching { api.undoStatement(groupRows) }.exceptionOrNull() is AnswerChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun discoverSourceDoesNotChangeScrobbling() = runBlocking {
        val off = """{"items":[{"target":"listenbrainz","name":"ListenBrainz","kind":"not_this_source","created_at":1}]}"""
        val api = session("""{"items":[]}""", off, off, off, "deleted")
        api.excludeListenBrainz()
        assertEquals("listenbrainz", sent().getString("target"))
        assertEquals("not_this_source", sent().getString("kind"))
        val source = api.tunings().statements().single()
        api.undoStatement(source)
        assertTrue(calls.all { it.url.encodedPath.startsWith("/dn/api/v3/discover/tunings") })
        assertNull(calls.last().url.queryParameter("group"))
        assertTrue(calls.last().url.encodedPath.endsWith("/not_this_source/listenbrainz"))
    }

    @Test fun recommendationsLinkOnlyIdentifiedSeedsAndCheckWrites() = runBlocking {
        val why = """{"release_group_mbid":"$group","seeds":[$seed,{"name":"No ID"},$seed]}"""
        val api = session(week, why, taste, """{"items":[]}""", tuned, tuned, tuned, "deleted")
        val reason = api.pickReason(api.weekly(WeeklyTab.Week).albums.single())
        assertEquals(artist, reason.seeds.single().id)
        val group = api.discoverTaste().groups.single()
        assertEquals(0.6, group.share, 0.0)
        val band = group.artists.single()
        assertEquals(42L, band.plays)
        api.tune(band, Influence.Less)
        assertEquals("/dn/api/v3/discover/tunings", calls.last().url.encodedPath)
        assertEquals("less_from_seed", sent().getString("kind"))
        assertEquals(artist, sent().getString("target"))
        val preference = api.tunings().single()
        api.undoTuning(preference)
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/discover/tunings/less_from_seed/$artist", calls.last().url.encodedPath)
    }

    @Test fun staleIndividualGroupAndUnknownPreferencesArePreserved() = runBlocking {
        val grouped = tuned.replace("{\"target\"", "{\"group_label\":\"Band and more\",\"target\"")
        val api = session(taste, tuned, tuned.replace(":9", ":10"), grouped, tuned.replace("less_from_seed", "future"), tuned)
        val band = api.discoverTaste().groups.first().artists.first()
        val previous = api.tunings().single()
        assertTrue(runCatching { api.undoTuning(previous) }.exceptionOrNull() is AnswerChanged)
        repeat(2) {
            val row = api.tunings().single()
            assertFalse(row.individual)
            assertTrue(runCatching { api.undoTuning(row) }.isFailure)
        }
        assertTrue(runCatching { api.tune(band, Influence.More) }.exceptionOrNull() is AnswerChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun partialAlbumUsesOnlyAnUnambiguousEditionAndVerifiedRequests() = runBlocking {
        val pin = Pin(Kind.Album, "record01", "Signals")
        val track = Track("1", "Changed name", "Band", "", pin.id, trackNumber = 2)
        val other = """{"release_mbid":"$group","is_owned":false}"""
        val only = """{"release_mbid":"$artist","is_owned":true}"""
        val rows = """{"tracks":[{"disc_number":1,"position":1,"title":"New","recording_id":"$group"},
            {"disc_number":1,"position":2,"title":"Original name"}]}"""
        val api = session("unavailable", """{"items":[$other,$only]}""", rows,
            "unavailable", """{"items":[$other,{"release_mbid":"$artist"}]}""")
        val profile = AlbumProfile(null, "", group, null, "", null, "Band", 2)
        assertTrue(api.missingAlbumSongs(pin, profile, listOf(track)).isEmpty())
        assertTrue(calls.isEmpty())
        val entry = api.missingAlbumSongs(pin, null, listOf(track)).single()
        assertEquals("New", entry.preview?.title)
        assertNull(entry.request)
        assertTrue(api.missingAlbumSongs(pin, null, listOf(track)).isEmpty())
        assertEquals(5, calls.size)
    }

    @Test fun partialAlbumPrefersExactEditionAndSkipsVideoOrMismatchedRows() = runBlocking {
        val pin = Pin(Kind.Album, "record01", "Signals")
        val profile = AlbumProfile(null, "", group, null, "", artist)
        val song = Track("1", "Second signal", "Band", "Signals", "record01")
        val body = """{"selected_release_mbid":"$artist","video_discs":[{"disc_number":2}],"tracks":[
            {"title":"First signal","disc_number":1,"position":1,"recording_id":"$group"},
            {"title":" Second Signal ","disc_number":1,"position":2},
            {"title":"Video","disc_number":2,"position":1},
            {"title":"Film","disc_number":3,"position":1,"media_format":"DVD-Video"}]}"""
        val api = session(body, body.replace(artist, group), body)
        assertTrue(api.missingAlbumSongs(pin, profile, emptyList()).isEmpty())
        assertTrue(api.missingAlbumSongs(pin, profile, listOf(song.copy(albumId = "other"))).isEmpty())
        assertTrue(calls.isEmpty())
        val missing = api.missingAlbumSongs(pin, profile, listOf(song)).single()
        assertEquals("First signal", missing.song.title)
        assertEquals("Band", missing.preview?.artist)
        assertEquals("/dn/api/v3/albums/$group/editions/$artist/tracks", calls.single().url.encodedPath)
        assertTrue(runCatching { api.missingAlbumSongs(pin, profile, listOf(song)) }.isFailure)
        val fallback = api.missingAlbumSongs(pin, null, listOf(song)).single()
        assertEquals("/dn/api/v3/albums/record01/tracks", calls.last().url.encodedPath)
        assertFalse(requireNotNull(fallback.request).intake().has("release_group_mbid"))
        api.offlineOnly = true
        assertTrue(api.missingAlbumSongs(pin, profile, listOf(song)).isEmpty())
        assertEquals(3, calls.size)
    }

    @Test fun editionSamplesMatchRecordingsBeforeTitlesAndRespectFlamePreferences() = runBlocking {
        val edition = AlbumEdition(artist, "Deluxe", false, false)
        val item = CatalogItem(CatalogKind.Album, "Record", "First + Last", "", false, group)
        val api = session("""{"tracks":[
            {"disc_number":1,"position":1,"title":"Renamed","recording_id":"$group"},
            {"disc_number":1,"position":2,"title":"A & B","recording_id":"$artist"},
            {"disc_number":1,"position":3,"title":" a & b ","recording_id":"bad"},
            {"disc_number":2,"position":1,"title":"Bonus","recording_id":"$artist"}]}""",
            """{"track_popularity_flames":"off"}""", """{"track_popularity_flames":"standouts"}""",
            """{"recordings":{"$artist":{"listens":400,"listeners":21}}}""", "{}")
        val songs = api.editionSongs(item, edition)
        val owned = Track("1", "A & B", "", "", "", seed = RadioSeed(null, null, group, null))
        val samples = edition.songPreviews(songs, listOf(owned), item.artist, item.title)
        assertEquals(setOf(1, 3), samples.keys)
        assertNull(songs[2].recording)
        assertTrue(edition.songPreviews(songs, emptyList(), " ", "Record").isEmpty())
        assertTrue(edition.copy(owned = true).songPreviews(songs, emptyList(), "Band", "Record").isEmpty())
        assertTrue(api.editionFlames(songs.drop(1)).isEmpty())
        assertEquals(1, calls.size)
        assertTrue(api.editionFlames(songs).isEmpty())
        assertEquals(2, calls.size)
        assertEquals(mapOf(artist to Flame.Standout), api.editionFlames(songs))
        assertEquals(2, sent().getJSONArray("recording_mbids").length())
        api.previews(samples.getValue(1))
        assertEquals("/dn/api/v3/discover/track-preview", calls.last().url.encodedPath)
        assertEquals("First + Last", calls.last().url.queryParameter("artist"))
        assertEquals("A & B", calls.last().url.queryParameter("track"))
    }

    @Test fun upcomingReleasesSendExplicitDatesOnlyToSupportedServers() = runBlocking {
        val modern = """{"version":"3.6.0"}"""
        val older = """{"version":"3.5.0"}"""
        val upcoming = """{"items":[{"title":"Album","artist_name":"Artist","release_group_mbid":"$group",
            "first_release_date":"2098-04-06","in_library":false}]}"""
        val scheduled = """{"success":true,"musicbrainz_id":"$group","status":"queued","scheduled_for":"2098-04-06"}"""
        val queued = """{"success":true,"musicbrainz_id":"$group","status":"queued"}"""
        val api = session(modern, upcoming, modern, scheduled, older, queued, older)
        val feed = api.explore(ExploreSection.Releases, upcoming = true)
        assertNull(feed.seenSection)
        assertEquals("upcoming", calls.last().url.queryParameter("window"))
        val release = feed.items.single().album!!.sample
        assertEquals("Scheduled for 2098-04-06", api.requestAlbum(release, null))
        assertEquals("2098-04-06", sent().getString("release_date"))
        assertEquals("Requested", api.requestAlbum(release, null))
        assertFalse(sent().has("release_date"))
        assertTrue(runCatching { api.explore(ExploreSection.Releases, upcoming = true) }.isFailure)
        assertEquals("version", calls.last().url.pathSegments.last())
    }

    @Test fun validateDatePrecisionBeforeScheduling() {
        for (bad in listOf("2098", "2098-2", "2098-00", "2098-02-30", "2098-04-09Z", "2000-01-01")) {
            assertNull(releaseDate(bad, future = true))
        }
        assertEquals("2098-04", releaseDate("2098-04", future = true))
        assertNull(releaseDate("2098-04"))
    }

    @Test fun catalogRequestRechecksEditionAndSendsExactlyTheConfirmedGroupAndRelease() = runBlocking {
        val release = "33333333-3333-4333-8333-333333333333"
        val editions = """{"items":[{"release_mbid":"$release","title":"Deluxe","is_owned":false,"is_pinned":false}]}"""
        val api = session("""{"albums":[{"title":"Live","artist":"Band","kind":"album","in_library":false,
            "musicbrainz_id":"$group","requested":false}],"tracks":[]}""", editions,
            """{"selected_release_mbid":"$release","tracks":[{"title":"Song","disc_number":2,"position":1}]}""",
            editions, """{"success":true,"musicbrainz_id":"$group","status":"awaiting_approval"}""")
        val item = api.catalogSearch("Live").items.single()
        val choice = api.albumEditions(item).single()
        assertEquals("2.1", api.editionSongs(item, choice).single().number)
        assertEquals("/dn/api/v3/albums/$group/editions/$release/tracks", calls.last().url.encodedPath)
        assertEquals("Awaiting approval", api.requestAlbum(item, choice))
        assertEquals("/dn/api/v3/requests/albums", calls.last().url.encodedPath)
        assertEquals(release, sent().getString("release_mbid"))
        assertEquals(group, sent().getString("musicbrainz_id"))
        assertFalse(sent().has("monitor_artist"))
    }

    @Test fun rejectsStaleOrOwnedEditionsAndWrongReceipts() = runBlocking {
        val api = session("""{"items":[]}""", """{"items":[{"release_mbid":"$artist","is_owned":true}]}""",
            """{"success":true,"musicbrainz_id":"$artist","status":"queued"}""")
        val choice = AlbumEdition(artist, "CD", false, false)
        val item = CatalogItem(CatalogKind.Album, "Album", "Band", "", false, group, true)
        repeat(2) { assertTrue(runCatching { api.requestAlbum(item, choice) }.isFailure) }
        assertTrue(runCatching { api.requestAlbum(CatalogItem(CatalogKind.Track, "Song", "Band", "", false), null) }.isFailure)
        assertEquals(listOf("GET", "GET"), calls.map { it.method })
        assertTrue(runCatching { api.requestAlbum(item, null) }.isFailure)
        assertFalse(sent().has("release_mbid"))
        assertEquals(3, calls.size)
    }

    private val loved = """{"artist_mbid":"$artist","artist_name":"Band","stated_at":1797000000000}"""
    private val saved = """{"items":[$loved],"limit":1}"""

    @Test fun artistShortcutReadsOnlyTheCurrentListenersList() = runBlocking {
        val page = session(saved).discoverChoices(artistsOnly = true)
        assertTrue(page.loved!!.full)
        assertEquals("/dn/api/v3/discover/stated-artists", calls.single().url.encodedPath)
        assertEquals("GET", calls.single().method)
    }

    @Test fun loveAndRemoveAreScopedToStatedArtists() = runBlocking {
        val api = session("""{"items":[],"limit":1}""", loved, saved, list, tuned, saved, "deleted")
        api.loveArtist(CatalogArtist(artist, "Band", "", null))
        assertEquals("PUT", calls.last().method)
        assertEquals("/dn/api/v3/discover/stated-artists/$artist", calls.last().url.encodedPath)
        assertEquals(listOf("artist_name"), sent().keys().asSequence().toList())
        assertEquals("Band", sent().getString("artist_name"))
        val page = api.discoverChoices()
        assertTrue(page.loved!!.full)
        assertEquals(listOf("love:$artist", "answer:artist:$artist", "tune:$artist"), page.items.map { it.key })
        assertEquals("Your tuning", page.ordered("tune:$artist").first().section)
        api.undoChoice(page.items.first())
        assertEquals("DELETE", calls.last().method)
        assertEquals(calls[1].url, calls.last().url)
    }

    @Test fun guardFullAndChangedListsAndSpecialPurposeArtists() = runBlocking {
        val api = session(saved, saved, saved.replace("1797000000000", "1797000000001"))
        val special = CatalogArtist("89ad4ac3-39f7-470e-963a-56509c546377", "Various Artists", "", null)
        assertFalse(special.canLove)
        assertTrue(runCatching { api.loveArtist(special) }.isFailure)
        assertTrue(runCatching { api.loveArtist(CatalogArtist(group, "Other", "", null)) }.exceptionOrNull() is AnswerChanged)
        val previous = api.lovedArtists().items.single()
        assertTrue(runCatching { api.removeLovedArtist(previous) }.exceptionOrNull() is AnswerChanged)
        assertEquals(listOf("GET", "GET", "GET"), calls.map { it.method })
    }

    @Test fun choicePreviewsRespectHeadingsAndPartialServers() = runBlocking {
        val api = session("unavailable", list, groupedRows, fullTaste)
        val shelves = listOf(HomeShelf.Told, HomeShelf.Groups)
        val headings = api.homePicks(shelves, headings = shelves.toSet())
        assertEquals(shelves.toSet(), headings.previews.keys)
        assertTrue(headings.previews.values.all { it.cards.isEmpty() })
        assertTrue(calls.isEmpty())
        val result = api.homePicks(shelves)
        val preview = result.previews.getValue(HomeShelf.Told)
        assertTrue(preview.note.contains("Artists you love"))
        assertEquals(listOf("answer:artist:$artist", "tune:$artist"), preview.cards.map { it.preference })
        assertEquals(artist, result.previews.getValue(HomeShelf.Groups).cards.single().preference)
    }

    @Test fun unsupportedPreferencesRemainReadOnlyAndInvalidArtistListsStayUnavailable() = runBlocking {
        val api = session("""{"items":[$loved,$loved],"limit":10}""", list.replace("not_artist", "future"), "unavailable")
        val page = api.discoverChoices()
        assertNull(page.loved)
        val item = page.items.single()
        assertFalse(item.editable)
        assertTrue(runCatching { api.undoChoice(item) }.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun suggestOnlyEligibleArtistsAndOpenSelectedGroupFirst() = runBlocking {
        val candidate = """{"kind":"artist","title":"Band","disambiguation":"UK","musicbrainz_id":"$artist"}"""
        val api = session("""{"status":"partial","results":[$candidate,$candidate,
            {"kind":"album","title":"Album","musicbrainz_id":"$group"},
            {"kind":"artist","title":"Local only"},
            {"kind":"artist","title":"Various","musicbrainz_id":"89ad4ac3-39f7-470e-963a-56509c546377"}]}""",
            """{"updating":false,"groups":[{"anchor_name":"Local","share":0.6,"artists":[$seed]},
                {"anchor_name":"Other","share":0.4,"anchor_artist_mbid":"$group","artists":[]}]}""")
        assertTrue(api.suggestLovedArtists(" x ").artists.isEmpty())
        val result = api.suggestLovedArtists(" Band & Co ")
        assertEquals("UK", result.artists.single().detail)
        assertTrue(result.incomplete)
        assertEquals("/dn/api/v3/search/suggest", calls.single().url.encodedPath)
        assertEquals("Band & Co", calls.single().url.queryParameter("q"))
        assertEquals("10", calls.single().url.queryParameter("limit"))
        val groups = api.discoverTaste()
        assertEquals("Other", groups.ordered(group).first().name)
        assertEquals("Local", groups.ordered("missing").first().name)
    }
}
