package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseReviewTest {
    private val me = """{"id":"listener","role":"user"}"""
    private val admin = """{"id":"admin","role":"admin"}"""
    private val group = "11111111-1111-4111-8111-111111111111"
    private val track = "22222222-2222-4222-8222-222222222222"
    private val active = """{"items":[{"user_id":"listener","request_kind":"track","track_title":"Track","requested_at":13,
        "musicbrainz_id":"$track","track_release_group_mbid":"$group","status":"queued","task_state":"awaiting_review","task_id":"t"}]}"""
    private val tasks = """{"items":[{"id":"t","release_group_mbid":"$group","user_id":"listener","status":"queued",
        "held_for_review":false,"search_job_id":"j","candidate_index":null}],"page_size":1}"""
    private val job = """{"job_id":"j","release_group_mbid":"$group","status":"completed","candidates":[
        {"candidate_index":9,"title":"Record","tier":"refused","source":"plugin:Source","format":"FLAC","size_bytes":1234,
        "note":{"text":"Large"},"refusal":["over_size_cap"],"files":[{"filename":"private/Track.flac","size":1234}]}]}"""
    private val calls = mutableListOf<Request>()
    private fun session(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari-tv",
        { request, _ ->
            calls += request
            Reply(200, responses[calls.lastIndex].toByteArray())
        }, { 0 }, {}).Session("test", "TV")

    @Test fun addingSongsRequiresFreshApprovalWhenCountChanges() = runBlocking {
        val cards = """{"cards":[],"library_adds":[{"id":"adds:b","user_id":"b","created_at":"now","requester_name":"B","waiting":2,
            "items":[{"album_id":"one","title":"First","artist_name":"A","songs":1,"asked_at":"now"},
                     {"album_id":"two","title":"Second","artist_name":"A","songs":null,"asked_at":"later"}]}]}"""
        val api = session(admin, "{}", cards, admin, "{}", cards.replace("\"songs\":1", "\"songs\":2"))
        val card = api.playlistApprovals().single()
        assertTrue(card.items.first().partialAdd)
        assertEquals(1, card.items.first().songs)
        assertFalse(card.items.last().partialAdd)
        assertTrue(runCatching { api.decidePlaylist(card, setOf("one")) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    private val scheduled = """{"items":[{"user_id":"listener","request_kind":"album","album_title":"Album","requested_at":13,
        "musicbrainz_id":"$group","status":"queued","scheduled_for":"2098-04-06","waiting_reason":"scheduled_for_release"}]}"""
    private val modern = """{"version":"3.6.0"}"""

    @Test fun scheduledRequestsRevalidateBeforeEarlyDispatch() = runBlocking {
        val api = session(me, scheduled, modern, me, scheduled, """{"success":true}""",
            modern, me, scheduled.replace("2098-04-06", "2098-04-08"), """{"version":"3.5.0"}""")
        val entry = api.requestActivity(RequestLane.Mine).items.single()
        assertEquals("Scheduled", entry.status)
        assertTrue(entry.detail.contains("2098-04-06"))
        val request = entry.request!!
        assertEquals(listOf(RequestAction.SearchNow, RequestAction.Cancel), request.actions)
        api.changeRequest(request, RequestAction.SearchNow)
        assertEquals("/dn/api/v3/requests/active/$group/dispatch-now", calls.last().url.encodedPath)
        assertNull(calls.last().url.query)
        repeat(2) { assertTrue(runCatching { api.changeRequest(request, RequestAction.SearchNow) }.exceptionOrNull() is RequestChanged) }
        assertEquals(1, calls.count { it.method == "POST" })
    }

    @Test fun earlyDispatchRestrictedToOwnerOrAdminAndUnstartedAlbums() = runBlocking {
        val shared = scheduled.replace("listener", "other")
        val api = session(me, shared, admin, modern, shared, me, scheduled.replace("queued", "awaiting_approval"),
            me, scheduled.replace("scheduled_for_release", "settings_unreadable"), me, scheduled.replace("2098-04-06", "2098-02-31"))
        assertEquals(listOf(RequestAction.Withdraw), api.requestActivity(RequestLane.Mine).items.single().request!!.actions)
        assertTrue(RequestAction.SearchNow in api.requestActivity(RequestLane.All).items.single().request!!.actions)
        for (status in listOf("Awaiting approval", "Waiting for server settings", "Scheduled")) {
            val row = api.requestActivity(RequestLane.Mine).items.single()
            assertEquals(status, row.status)
            assertFalse(RequestAction.SearchNow in row.request!!.actions)
        }
    }

    @Test fun serverOutagesRespectViewerAndOlderServers() = runBlocking {
        val paused = """{"items":[],"page_size":30,"sources_paused":true,"client_issues":[
            {"client":"deemix","kind":"not_signed_in"},{"client":"private","kind":"not_set_up"}]}"""
        val api = session(me, paused, admin, "{}", paused, admin, "{}", """{"items":[],"page_size":30}""")
        val listener = api.serverDownloads()
        val manager = api.serverDownloads()
        val legacy = api.serverDownloads()
        assertEquals("DN downloads are paused until a source is available.", listener.sourceNotice)
        assertEquals("DN downloads are paused until a source is available.\ndeemix needs sign-in.", manager.sourceNotice)
        assertNull(legacy.sourceNotice)
        assertNull(api.downloadSourcesPage(listener))
        assertNull(api.downloadSourcesPage(legacy))
        assertEquals("https://music.example/dn/settings?tab=sources", api.downloadSourcesPage(manager))
        assertEquals("https://music.example/dn/profile#my-scrobble-servers", api.scrobbleServersPage)
    }

    @Test fun filteredHistoryRetryRechecksSamePageAndSortAndUsesTrackReleaseCover() = runBlocking {
        val items = """{"page":2,"total":40,"total_pages":2,"items":[{"user_id":"listener","request_kind":"track",
            "artist_name":"Band","track_title":"Track","requested_at":13,"completed_at":16,"musicbrainz_id":"$track",
            "track_release_group_mbid":"$group","status":"failed"}]}"""
        val api = session(me, items, me, items, """{"success":true}""")
        val page = api.requestActivity(RequestLane.History, 2, RequestHistoryFilter(RequestHistoryStatus.Failed, RequestHistoryOrder.Oldest))
        assertEquals(40, page.total)
        val row = page.items.single()
        assertEquals(group, row.media?.group)
        assertEquals(16L, row.media?.timestamp)
        assertEquals(CatalogKind.Track, row.media?.sample()?.kind)
        api.changeRequest(row.request!!, RequestAction.Retry)
        assertEquals("failed", calls[1].url.queryParameter("status"))
        assertEquals("oldest", calls[1].url.queryParameter("sort"))
        assertEquals("2", calls[1].url.queryParameter("page"))
        assertEquals(calls[1].url, calls[3].url)
        assertEquals("POST", calls.last().method)
    }

    @Test fun trackReviewUsesContainingGroupAndOriginalCandidateIndexWithExplicitOverride() = runBlocking {
        val api = session(me, active, """{"items":[{"id":"other"}],"page_size":1}""", tasks, job,
            me, active, tasks, job, """{"task_id":"started"}""")
        val row = api.requestActivity(RequestLane.Mine).items.single()
        val review = api.releaseReview(row.request!!)
        assertEquals(group, calls[2].url.queryParameter("release_group_mbid"))
        assertEquals("2", calls[3].url.queryParameter("page"))
        val match = review.matches.single()
        assertEquals(listOf("Track.flac"), match.files)
        assertEquals("Exceeds your size limit", match.warnings.single())
        assertTrue(runCatching { api.selectRelease(review, match, false) }.isFailure)
        assertEquals(5, calls.size)
        api.selectRelease(review, match, true)
        assertEquals(1, calls.count { it.method != "GET" })
        assertEquals("/dn/api/v3/downloads/search/j/pick", calls.last().url.encodedPath)
        val body = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals(9, body.getInt("candidate_index"))
        assertTrue(body.getBoolean("confirm_policy_break"))
    }

    @Test fun changedCandidateOrTaskCannotStartADownload() = runBlocking {
        val api = session(me, active, tasks, job, me, active, tasks, job.replace("private/", "different/"),
            me, active.replace("awaiting_review", "importing"))
        val review = api.releaseReview(api.requestActivity(RequestLane.Mine).items.single().request!!)
        assertTrue(runCatching { api.selectRelease(review, review.matches.single(), true) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.endSearch(review, SearchEnd.Stop) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun skipsHeldTasksAndUnknownPolicyAndStopsRepeatedTaskPages() = runBlocking {
        val repeat = """{"items":[{"id":"other"}],"page_size":1}"""
        val api = session(me, active, tasks.replace("false","true"), repeat, repeat, tasks, job.replace("over_size_cap","future"))
        val handle = api.requestActivity(RequestLane.Mine).items.single().request!!
        repeat(2) { assertTrue(runCatching { api.releaseReview(handle) }.exceptionOrNull() is RequestChanged) }
        val review = api.releaseReview(handle)
        assertFalse(review.matches.single().canPick)
        assertEquals(7, calls.size)
    }

    @Test fun onlyStableNewAdminCanReviewOtherAccountsAndMineFiltersLegacyServers() = runBlocking {
        val api = session(admin, "{}", active, admin, """{"version":"3.4.0-rc1"}""", active,
            admin, """{"version":"v3.4.0+dist"}""", active, me)
        assertTrue(api.requestActivity(RequestLane.Mine).items.isEmpty())
        assertFalse(api.requestActivity(RequestLane.All).items.single().request!!.canReview)
        assertTrue(api.requestActivity(RequestLane.All).items.single().request!!.canReview)
        assertTrue(runCatching { api.requestActivity(RequestLane.Approvals) }.isFailure)
        assertEquals("/dn/api/v3/me", calls.last().url.encodedPath)
    }

    @Test fun withdrawalUsesRecordingIdAndKindAndRechecksBeforeCancellation() = runBlocking {
        val shared = active.replace("listener","other")
        val api = session(me, shared, me, shared, """{"success":true}""", me, active, me, active.replace("13","14"))
        val handle = api.requestActivity(RequestLane.Mine).items.single().request!!
        assertFalse(handle.canReview)
        assertEquals(listOf(RequestAction.Withdraw), handle.actions)
        api.changeRequest(handle, RequestAction.Withdraw)
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/requests/active/$track", calls.last().url.encodedPath)
        assertEquals("track", calls.last().url.queryParameter("kind"))
        val own = api.requestActivity(RequestLane.Mine).items.single().request!!
        assertTrue(runCatching { api.changeRequest(own, RequestAction.Cancel) }.exceptionOrNull() is RequestChanged)
        assertEquals(1, calls.count { it.method != "GET" })
    }

    private val cards = """{"cards":[{"id":"33333333-3333-4333-8333-333333333333","name":"Weekend","requester_name":"Listener","created_at":"2026-10-11T11:11:11Z","source":"playlist","waiting":2,"items":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","title":"Album 1","artist_name":"Artist","song_count":2},{"musicbrainz_id":"22222222-2222-4222-8222-222222222222","title":"Album 2","artist_name":"Artist"}]}]}"""

    @Test fun playlistDecisionsSendOnlyApprovedGroups() = runBlocking {
        val api = session(admin, "{}", cards, admin, "{}", cards, """{"approved":1,"rejected":1,"skipped":0}""")
        val card = api.playlistApprovals().single()
        assertEquals(2, card.items.first().songs)
        api.decidePlaylist(card, setOf(group))
        val request = calls.last()
        assertEquals("/dn/api/v3/requests/approvals/batches/" + card.id + "/decide", request.url.encodedPath)
        val data = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
        assertEquals("""{"approve":["$group"]}""", data)
    }

    @Test fun songApprovalsUseRecordingIDsAndRefuseChangedAlbumsOrUnknownKinds() = runBlocking {
        val songs = """{"cards":[{"id":"33333333-3333-4333-8333-333333333333","name":"Weekend","requester_name":"Listener",
            "created_at":"2026-10-11T11:11:11Z","source":"import","request_kind":"track","waiting":1,
            "items":[{"musicbrainz_id":"$track","release_group_mbid":"$group","title":"Song","artist_name":"Artist","album_title":"Record"}]}]}"""
        val api = session(admin, "{}", songs, admin, "{}", songs, """{"approved":1,"rejected":0,"skipped":0}""",
            admin, "{}", songs.replace(group, "44444444-4444-4444-8444-444444444444"), admin, "{}", songs.replace("track", "future"))
        val card = api.playlistApprovals().single()
        assertTrue(card.tracks)
        assertEquals("Record", card.items.single().albumTitle)
        api.decidePlaylist(card, setOf(track))
        val body = Buffer().apply { requireNotNull(calls.last().body).writeTo(this) }.readUtf8()
        assertEquals("""{"approve":["$track"]}""", body)
        assertTrue(runCatching { api.decidePlaylist(card, setOf(track)) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.playlistApprovals() }.isFailure)
        assertEquals(1, calls.count { it.method == "POST" })
    }

    @Test fun changedPlaylistCannotSilentlyDeclineNewOrReplacedAlbums() = runBlocking {
        val api = session(admin, "{}", cards, admin, "{}", cards.replace(track, "33333333-3333-4333-8333-333333333333"))
        val card = api.playlistApprovals().single()
        assertTrue(runCatching { api.decidePlaylist(card, setOf(group)) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.none { it.method == "POST" })
    }

    @Test fun playlistDecisionsRequireAnAdminAndCompleteUniqueEntries() = runBlocking {
        val api = session(me, admin, "{}", cards.replace(track, group))
        assertTrue(runCatching { api.playlistApprovals() }.isFailure)
        assertEquals(1, calls.size)
        assertTrue(runCatching { api.playlistApprovals() }.isFailure)
    }

    @Test fun approvalsAndRetriesRespectStatus() = runBlocking {
        val approvals = active.replace("queued","awaiting_approval")
        val past = active.replace("queued","failed").replace("\"items\"", "\"page\":1,\"total_pages\":1,\"items\"")
        val api = session(admin,"{}",approvals,admin,"{}",approvals,"""{"success":true}""",
            me,past,me,past,"""{"success":false}""")
        val row = api.requestActivity(RequestLane.Approvals).items.single().request!!
        assertEquals(listOf(RequestAction.Approve, RequestAction.Reject), row.actions)
        api.changeRequest(row, RequestAction.Approve)
        assertEquals("/dn/api/v3/requests/approvals/$track/approve", calls.last().url.encodedPath)
        val retry = api.requestActivity(RequestLane.History).items.single().request!!
        assertTrue(runCatching { api.changeRequest(retry, RequestAction.Retry) }.exceptionOrNull() is RequestChanged)
        assertEquals("/dn/api/v3/requests/retry/$track", calls.last().url.encodedPath)
    }
    @Test fun ordinaryAlbumPickUsesNoOverrideAndKeepWatchingRequiresConfirmation() = runBlocking {
        val album = active.replace("\"track\"", "\"album\"").replace(track, group)
        val normal = job.replace("refused", "recommended").replace("[\"over_size_cap\"]", "[]")
            .replace("\"candidate_index\":9", "\"candidate_index\":0")
        val api = session(me, album, tasks, normal, me, album, tasks, normal, """{"task_id":"started"}""",
            me, album, tasks, normal, """{"success":true,"state":"watching"}""")
        val review = api.releaseReview(api.requestActivity(RequestLane.Mine).items.single().request!!)
        val match = review.matches.single()
        assertTrue(runCatching { api.selectRelease(review, match, true) }.isFailure)
        api.selectRelease(review, match, false)
        val body = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertFalse(body.getBoolean("confirm_policy_break"))
        assertEquals(0, body.getInt("candidate_index"))
        assertTrue(SearchEnd.Watch in review.choices)
        api.endSearch(review, SearchEnd.Watch)
        assertEquals("/dn/api/v3/downloads/search/j/dismiss", calls.last().url.encodedPath)
    }

    private fun taskPage(vararg tasks: String, size: Int = 30) =
        """{"page":1,"page_size":$size,"items":[${tasks.joinToString()}]}"""

    private fun task(id: String, status: String, extra: String = "", held: Boolean = false) =
        """{"id":"$id","status":"$status","user_id":"listener","download_type":"album","artist_name":"Artist",
        "album_title":"Title","release_group_mbid":"$group","source":"soulseek","attempt_number":1,"retry_count":0,
        "held_for_review":$held,"created_at":123.1,"files_completed":0,"files_total":4$extra}"""

    private val waiting = task("remote", "downloading", ""","candidate_index":4,"remote_queued":true,
        "has_next_source":true,"downloaded_bytes":0,"progress_percent":0""")
    private val failedTask = task("old", "partial", ""","year":2021,"retry_max":2,"next_retry_at":200,
        "reason":{"text":"Missing files"},"search_job_id":"prev","candidate_index":4,"source_username":"peer"""")

    private fun album(origin: String, pinned: Boolean = true, id: String = "old") =
        task(id, "partial", ""","origin":"$origin","edition_pinned":$pinned,"release_mbid":"$track"""")

    @Test fun editionIsDroppedOnlyByExplicitChoiceOnAnEligibleAlbum() = runBlocking {
        val page = taskPage(album("user"))
        val success = """{"success":true,"task_id":"new"}"""
        val api = session(me, page, me, page, success, me, page, success, me, page, """{"success":true}""",
            me, taskPage(album("approval")), me, taskPage(album("user", false)))
        val row = api.serverDownloads().items.single()
        assertTrue("Pinned edition" in row.detail)
        assertEquals(listOf(TransferAction.RetryPinned, TransferAction.RetryAny, TransferAction.Search, TransferAction.SearchAny), row.actions)
        api.changeTransfer(row, TransferAction.RetryPinned)
        assertNull(calls.last().url.query)
        api.changeTransfer(row, TransferAction.RetryAny)
        assertEquals("POST", calls.last().method)
        assertEquals("/dn/api/v3/downloads/tasks/old/retry", calls.last().url.encodedPath)
        assertEquals("drop_edition_pin=true", calls.last().url.query)
        repeat(3) { assertTrue(runCatching { api.changeTransfer(row, TransferAction.RetryAny) }.exceptionOrNull() is RequestChanged) }
        assertEquals(3, calls.count { it.method == "POST" })
    }

    @Test fun trackUpgradeMissingFilesAndUnknownOriginsNeverBroaden() = runBlocking {
        val page = taskPage(album("upgrade"), album("edition", id = "two"),
            album("future", id = "three"), album("user", id = "four").replace("\"album\"", "\"track\""),
            task("missing", "failed", ""","edition_pinned":true,"origin":"user""""))
        val rows = session(me, page).serverDownloads().items
        assertEquals(5, rows.size)
        assertTrue(rows.all { TransferAction.RetryAny !in it.actions && TransferAction.SearchAny !in it.actions })
        assertTrue(rows.last().actions.isEmpty())
    }

    @Test fun manualSearchDistinguishesReferenceFromPinAndRejectsReusedJob() = runBlocking {
        val pinned = taskPage(album("user"))
        val any = taskPage(album("user", false))
        val start = """{"status":"searching","job_id":"j"}"""
        val reference = job.replaceFirst("{", """{"edition_pinned":false,"release_mbid":"$track",""")
        val api = session(me, pinned, me, pinned, start, me, pinned, reference, me, pinned, start, me, pinned, reference,
            me, any, me, any, start)
        fun payload() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        val row = api.serverDownloads().items.single()
        val first = api.changeTransfer(row, TransferAction.Search).review!!
        assertEquals(track, payload().getString("release_mbid"))
        assertTrue(runCatching { api.releaseReview(first) }.exceptionOrNull() is RequestChanged)
        val second = api.changeTransfer(row, TransferAction.SearchAny).review!!
        assertFalse(payload().has("release_mbid"))
        assertEquals(1, api.releaseReview(second).matches.size)
        val unpinned = api.serverDownloads().items.single()
        assertEquals(listOf(TransferAction.Retry, TransferAction.Search), unpinned.actions)
        api.changeTransfer(unpinned, TransferAction.Search)
        assertFalse(payload().has("release_mbid"))
    }

    private val albumClear = """{"paths":{"/api/v3/downloads/clear":{"post":{"parameters":[
        {"in":"query","name":"release_group_mbid","schema":{"type":"string"}}]}}}}"""

    @Test fun albumDoesNotFallBackToGlobalClearOrExposeAnotherGroup() = runBlocking {
        val page = taskPage(task("a", "failed"))
        val api = session(me, page, "{}", albumClear.replace("query", "header"), albumClear, me,
            taskPage(task("a", "completed")), me, page.replace(group, track), albumClear, me, page, """{"cleared":1}""")
        val view = api.serverDownloads(group = group)
        assertEquals("Dismiss album notices", view.historyAction)
        assertTrue("this album only" in view.historyPrompt)
        repeat(2) { assertTrue(runCatching { api.hideDownloadHistory(view) }.exceptionOrNull() is AlbumDismissalUnavailable) }
        assertTrue(runCatching { api.hideDownloadHistory(view) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.serverDownloads(group = group) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.serverDownloads(group = "") }.isFailure)
        assertTrue(calls.all { it.method == "GET" })
        assertEquals(1L, api.hideDownloadHistory(view))
        val schema = calls.filter { it.url.encodedPath == "/dn/openapi.json" }
        assertEquals(4, schema.size)
        assertTrue(schema.all { it.header("Authorization") == null && it.header("Cache-Control") == "no-cache" })
        assertTrue(calls.filter { it.url.encodedPath.endsWith("/tasks") }.all { it.url.queryParameter("release_group_mbid") == group })
        assertEquals("/dn/api/v3/downloads/clear", calls.last().url.encodedPath)
        assertEquals("release_group_mbid=$group", calls.last().url.query)
    }

    @Test fun completedScheduledAndHeldTransfersDoNotOfferDismissal() = runBlocking {
        val page = taskPage(task("a", "completed"), failedTask, task("h", "failed", held = true))
        val api = session(me, page)
        val view = api.serverDownloads(group = group)
        assertFalse(view.canHideHistory)
        assertTrue(runCatching { api.hideDownloadHistory(view) }.exceptionOrNull() is RequestChanged)
        assertEquals(2, calls.size)
    }

    @Test fun hideHistoryChecksScopeAndUsesTheServersTotal() = runBlocking {
        val api = session(me, taskPage(task("t", "completed")), me, """{"cleared":39}""")
        val page = api.serverDownloads()
        assertTrue(page.historyPrompt.contains("for your account across all pages"))
        assertEquals(39L, api.hideDownloadHistory(page))
        assertEquals("POST", calls.last().method)
        assertEquals("/dn/api/v3/downloads/clear", calls.last().url.encodedPath)
    }

    @Test fun hideHistoryRequiresKnownHistoryAndUnchangedRole() = runBlocking {
        val version = """{"version":"3.4.0"}"""
        val api = session(me, taskPage(waiting, failedTask, task("h", "failed", held = true)),
            admin, version, taskPage(task("t", "completed")), me)
        assertFalse(api.serverDownloads().canHideHistory)
        val page = api.serverDownloads()
        assertTrue(page.historyPrompt.contains("everyone on this server"))
        assertTrue(runCatching { api.hideDownloadHistory(page) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun exactLastDownloadPageDoesNotRequestExtraLanes() = runBlocking {
        val last = taskPage(waiting, size = 1)
        assertFalse(session(me, """{"has_more":false,""" + last.drop(1)).serverDownloads().hasMore)
        assertEquals(2, calls.size)
    }

    @Test fun downloadsIncludeOlderActiveLanesOnlyOnceAndRespectOwnershipAndHolds() = runBlocking {
        val held = task("h", "failed", held = true)
        val other = task("foreign", "queued").replace("listener", "other")
        val api = session(me, taskPage(held, failedTask, waiting, other, size = 4), taskPage(waiting),
            taskPage(task("import", "processing")), taskPage(task("choose", "queued", ""","search_job_id":"j""""), waiting))
        val page = api.serverDownloads()
        assertTrue(page.hasMore)
        assertEquals(listOf("h", "choose", "import", "remote", "old"), page.items.map { it.id })
        assertEquals(listOf("downloading", "processing", "queued"), calls.takeLast(3).map { it.url.queryParameter("status") })
        assertTrue(page.items.first().actions.isEmpty())
        assertNotNull(page.items[1].review)
        assertEquals(TransferStage.Queued, page.items[3].stage)
        val last = page.items.last()
        assertEquals("Missing files", last.reason)
        assertEquals(TransferStage.Retries, last.stage)
        assertEquals(listOf(TransferAction.Retry, TransferAction.Search, TransferAction.Stop), last.actions)
    }

    @Test fun switchingSourcesRechecksAttemptBytesAndUsesExpectedIndex() = runBlocking {
        val page = taskPage(waiting)
        val api = session(me, page, me, page.replace("index\":4", "index\":6"), me, page.replace("bytes\":0", "bytes\":3"),
            me, page, """{"success":true,"candidate_index":5}""")
        val row = api.serverDownloads().items.single()
        repeat(2) { assertTrue(runCatching { api.changeTransfer(row, TransferAction.Next) }.exceptionOrNull() is RequestChanged) }
        assertTrue(calls.all { it.method == "GET" })
        api.changeTransfer(row, TransferAction.Next)
        assertTrue(calls.last().url.encodedPath.endsWith("/downloads/tasks/remote/next-source"))
        assertEquals(4, JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8()).getInt("expected_candidate_index"))
    }

    @Test fun manualDownloadSearchReusesMatchReviewAndRevalidatesBeforePicking() = runBlocking {
        val page = taskPage(failedTask)
        val api = session(me, page, me, page, """{"status":"searching","job_id":"j"}""", me, page, job,
            me, page, job, """{"task_id":"new"}""")
        val row = api.serverDownloads().items.single()
        val search = api.changeTransfer(row, TransferAction.Search).review!!
        assertTrue(search.belongsTo(row))
        assertTrue(calls.last().url.encodedPath.endsWith("/downloads/search/album"))
        val payload = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals(group, payload.getString("release_group_mbid"))
        assertEquals(2021, payload.getInt("year"))
        val review = api.releaseReview(search)
        api.selectRelease(review, review.matches.single(), true)
        assertTrue(calls.last().url.encodedPath.endsWith("/downloads/search/j/pick"))
    }

    @Test fun adminImportAndScheduledRetriesAreGuardedByServerResponseAndRole() = runBlocking {
        val page = taskPage(failedTask)
        val version = """{"version":"3.4.0"}"""
        val api = session(admin, version, page, me, admin, version, page, """{"success":false}""",
            admin, version, page, """{"success":true,"task_id":"new"}""")
        val row = api.serverDownloads().items.single()
        assertTrue(TransferAction.Import in row.actions)
        assertTrue(runCatching { api.changeTransfer(row, TransferAction.Import) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(runCatching { api.changeTransfer(row, TransferAction.Stop) }.isFailure)
        assertTrue(calls.last().url.encodedPath.endsWith("/old/cancel"))
        api.changeTransfer(row, TransferAction.Retry)
        assertTrue(calls.last().url.encodedPath.endsWith("/old/retry"))
    }

    @Test fun pendingTaskCannotBePickedAfterTheWebClientSelectsAnotherSource() = runBlocking {
        val page = taskPage(task("choose", "queued", ""","search_job_id":"j""""),
            task("malformed", "queued", ""","search_job_id":"../j""""))
        val changed = taskPage(task("choose", "queued", ""","search_job_id":"j","candidate_index":9"""))
        val api = session(me, page, me, page, job, me, changed)
        val items = api.serverDownloads().items
        assertNull(items.last().review)
        assertTrue(items.all { it.actions.isEmpty() })
        val review = api.releaseReview(items.first().review!!)
        assertTrue(runCatching { api.selectRelease(review, review.matches.single(), true) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }
}
