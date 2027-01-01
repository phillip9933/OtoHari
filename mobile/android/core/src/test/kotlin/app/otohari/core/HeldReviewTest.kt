package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HeldReviewTest {
    @Test fun optionalAudioAndAdminOwnership() = runBlocking {
        val wire = page.replace("\"id\":8", """"id":8,"user_id":"u","user_name":"River"""")
            .replace("\"id\":4", """"id":4,"sample_rate":44100,"bit_depth":16,"bit_rate":910""")
        val api = session(admin, wire, me, wire, admin, page)
        val entry = api.heldReview().entries.single()
        assertEquals("River", entry.ownerName)
        assertEquals("16-bit · 44100 Hz · 910 kbps", entry.files.first { it.id == 4L }.detail)
        assertEquals("", api.heldReview().entries.single().ownerName)
        assertEquals("", api.heldReview().entries.single().ownerName)
    }

    private val calls = mutableListOf<Request>()
    private val me = """{"id":"u","role":"user"}"""
    private val admin = """{"id":"a","role":"admin"}"""
    private val group = "12121212-1212-4121-8121-121212121212"
    private val page = """{"entries":[{"id":8,"state":"held","origin":"import_folder","album_title":"Album","created_at":42,
        "artist_name":"Artist","recording_mbid":"$group","files":[
        {"id":4,"original_name":"two.wav","track_number":2,"source_task_id":"mine","created_at":10,"actions":["use_this_version","get_from_album"]},
        {"id":3,"original_name":"one.wav","track_number":1,"source_task_id":"mine","created_at":11,"actions":["recheck","retry","future"]},
        {"id":5,"original_name":"other.wav","track_number":3,"source_task_id":"theirs","created_at":13,"actions":["import"]}]}]}"""
    private val receipt = """{"imported":1,"already_owned":0,"discarded":0,"still_held":1,"message":"Done."}"""

    private fun session(vararg replies: String) = DroppedNeedle("https://example.test/path", "otohari", { call, limit ->
        val text = replies[calls.size]
        calls.add(call)
        when (text) {
            "audio", "html" -> {
                assertEquals(2_097_152L, limit)
                Reply(206, byteArrayOf(1, 2), if (text == "audio") "audio/flac" else "text/html")
            }
            "missing" -> Reply(404, byteArrayOf())
            else -> Reply(200, text.toByteArray())
        }
    }, { 0L }, {}).Session("secret", "TV")

    private fun posted() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())

    private val head = """{"items":[{"id":9,"created_at":90,"state":"held","origin":"download","files":[
        {"id":11,"original_name":"x.flac","source_task_id":"mine","created_at":1,"actions":[]}]}],
        "next_cursor":"after_9","total":2}"""
    private val tail = page.replace("\"entries\"", "\"next_cursor\":null,\"items\"")
        .replace("\"original_name\":\"two.wav\"", "\"original_name\":\"upload/two.wav\",\"display_name\":\"two.wav\"")

    @Test fun reviewFollowsScopedCursorAndRechecksSecondPage() = runBlocking {
        val api = session(admin, head, admin, tail, admin, head, tail, receipt)
        val first = api.heldReview("mine")
        assertTrue(first.hasMore)
        assertEquals(2L, first.total)
        val all = api.moreHeld(first)
        assertFalse(all.hasMore)
        assertEquals(listOf(9L, 8L), all.entries.map { it.id })
        val entry = all.entries.last()
        assertEquals("two.wav", entry.files.last().name)
        api.applyHeld(all, entry, setOf(4L), HeldAction.Version)
        listOf(3, 6).forEach {
            assertEquals("mine", calls[it].url.queryParameter("task_id"))
            assertEquals("true", calls[it].url.queryParameter("all"))
            assertEquals("after_9", calls[it].url.queryParameter("cursor"))
        }
        assertTrue(calls.last().url.encodedPath.endsWith("/held/8/import"))
    }

    @Test fun paginationRejectsLoopsAndAccountChanges() = runBlocking {
        val api = session(admin, head, admin, head, me)
        val first = api.heldReview("mine")
        repeat(2) { assertTrue(runCatching { api.moreHeld(first) }.exceptionOrNull() is RequestChanged) }
        assertEquals(5, calls.size)
    }

    @Test fun changedOriginalBehindSameDisplayNameBlocksImport() = runBlocking {
        val api = session(admin, head, admin, tail, admin, head, tail.replace("upload/", "new/"))
        val all = api.moreHeld(api.heldReview("mine"))
        assertTrue(runCatching {
            api.applyHeld(all, all.entries.last(), setOf(4L), HeldAction.Version)
        }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun taskScopeSelectionAndExactImport() = runBlocking {
        val api = session(me, page, me, page, receipt)
        val review = api.heldReview("mine")
        val entry = review.entries.single()
        assertEquals(listOf(3L, 4L), entry.files.map { it.id })
        assertTrue(review.rechecks.isEmpty())
        assertEquals("mine", calls[1].url.queryParameter("task_id"))
        assertNull(calls[1].url.queryParameter("all"))
        assertTrue(entry.effect(HeldAction.Discard).contains("Permanently"))
        assertTrue(entry.eligible(setOf(3, 4), HeldAction.Match).isEmpty())
        assertTrue(runCatching { api.applyHeld(review, entry, setOf(3, 4), HeldAction.Version) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.applyHeld(review, entry, emptySet(), HeldAction.Discard) }.exceptionOrNull() is RequestChanged)
        assertEquals(2, calls.size)
        assertEquals("1 imported, 1 still held. Done.", api.applyHeld(review, entry, setOf(4), HeldAction.Version))
        assertEquals("/path/api/v3/held/8/import", calls.last().url.encodedPath)
        assertEquals("[4]", posted().getJSONArray("file_ids").toString())
    }

    @Test fun adminMatchingRechecksPermissionAndSendsGroupID() = runBlocking {
        val results = """{"results":[{"title":"Same","musicbrainz_id":"$group"},{"title":"Repeat","musicbrainz_id":"$group"},{"title":"Invalid"}]}"""
        val api = session(admin, page, results, admin, page, receipt)
        val review = api.heldReview()
        assertEquals("true", calls[1].url.queryParameter("all"))
        val choice = api.heldAlbums("A+B").single()
        assertEquals("A+B", calls.last().url.queryParameter("q"))
        api.applyHeld(review, review.entries.single(), setOf(3, 4), HeldAction.Match, choice)
        assertEquals("/path/api/v3/held/8/match", calls.last().url.encodedPath)
        assertEquals(group, posted().getString("release_group_mbid"))
        assertEquals("[3,4]", posted().getJSONArray("file_ids").toString())
    }

    @Test fun rejectStaleCopiesPermissionsAndUnsupportedServer() = runBlocking {
        val api = session(admin, page, me, page, admin, page.replace("two.wav", "new.wav"), admin, "missing")
        val review = api.heldReview()
        repeat(2) {
            val result = runCatching { api.applyHeld(review, review.entries.single(), setOf(4), HeldAction.Discard) }
            assertTrue(result.exceptionOrNull() is RequestChanged)
        }
        assertTrue(runCatching { api.heldReview() }.isFailure)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun authenticatedRangeNeverUsesACatalogProvider() = runBlocking {
        val api = session(me, page, "audio", "html", "full")
        val entry = api.heldReview().entries.single()
        val clip = api.previews(entry.files.first().sample(entry.artist)).single()
        assertArrayEquals(byteArrayOf(1, 2), api.previewBytes(clip))
        assertEquals("/path/api/v3/held/files/3/audio", calls.last().url.encodedPath)
        assertEquals("bytes=0-2097151", calls.last().header("Range"))
        assertEquals("Bearer secret", calls.last().header("Authorization"))
        repeat(2) { assertTrue(runCatching { api.previewBytes(clip) }.isFailure) }
    }

    private val needsEdition = page.replace("\"album_title\"", "\"check_album_id\":\"local\",\"album_title\"")
        .replace("\"original_name\":\"one.wav\"", "\"reason\":\"album_needs_check\",\"original_name\":\"one.wav\"")
    private val status = """{"album_id":"local","identity_revision":7,"state":"unidentified","files_by_itself":true,
        "candidates":[{"album_title":"Album","matched_files":0,"release_mbid":"$group"}]}"""
    private val plan = """{"album_id":"local","identity_revision":7,"release_mbid":"$group","title":"Album",
        "artist_name":"Artist","is_current":false,"kept_count":0,"extra_count":1,"missing_count":1,"duplicate_count":0,
        "other_version_count":0,"files":[{"local_track_id":"t1","title":"Other","fate":"extra"}],"tracks":[{"disc_number":1,"position":1,"title":"Song"}]}"""

    @Test fun editionRequiresExplicitOverrideAndOnlyRetriesEligibleFiles() = runBlocking {
        val saved = """{"status":{"album_id":"local","release_mbid":"$group","state":"chosen"}}"""
        val api = session(admin, needsEdition, status, plan, admin, needsEdition, status, plan, saved, receipt)
        val review = api.heldReview()
        val options = api.heldEditions(review.entries.single())
        val match = api.heldPlan(options, options.choices.single())
        assertTrue(match.automatic && match.overrideNeeded)
        assertEquals(listOf("1.1  Song · Missing", "Library · Other · extra"), match.tracks)
        assertTrue(runCatching { api.applyHeldPlan(review, match, setOf(3L), false) }.exceptionOrNull() is RequestChanged)
        assertTrue(runCatching { api.applyHeldPlan(review, match, setOf(3L, 4L), true) }.exceptionOrNull() is RequestChanged)
        assertEquals(4, calls.size)
        api.applyHeldPlan(review, match, setOf(3L), true)
        val put = calls[calls.lastIndex - 1]
        assertEquals("PUT", put.method)
        assertTrue(put.url.encodedPath.endsWith("/library/albums/local/edition"))
        val body = JSONObject(Buffer().also { put.body!!.writeTo(it) }.readUtf8())
        assertTrue(body.getBoolean("use_anyway"))
        assertEquals(group, body.getString("release_mbid"))
        assertEquals(7, body.getInt("expected_identity_revision"))
        assertTrue(calls.last().url.encodedPath.endsWith("/held/8/import"))
        assertEquals("[3]", posted().getJSONArray("file_ids").toString())
    }

    @Test fun differentLibraryFilesWithTheSameCountsRequireAnotherReview() = runBlocking {
        val api = session(admin, needsEdition, status, plan, admin, needsEdition, status, plan.replace("t1", "t2"))
        val review = api.heldReview()
        val options = api.heldEditions(review.entries.single())
        val match = api.heldPlan(options, options.choices.single())
        assertTrue(runCatching { api.applyHeldPlan(review, match, setOf(3L), true) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun editionChangedOnWebDoesNotWrite() = runBlocking {
        val api = session(admin, needsEdition, status, plan, admin, needsEdition, status, plan.replace(":7,", ":8,"))
        val review = api.heldReview()
        val options = api.heldEditions(review.entries.single())
        val match = api.heldPlan(options, options.choices.single())
        assertTrue(runCatching { api.applyHeldPlan(review, match, setOf(3L), true) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun confirmCurrentEditionReportsPartialOutcomeWithoutRetry() = runBlocking {
        val current = status.replace("\"unidentified\"", "\"unconfirmed\",\"release_mbid\":\"$group\"")
        val same = plan.replace("false", "true")
        val confirmed = """{"album_id":"local","release_mbid":"$group","state":"confirmed"}"""
        val api = session(admin, needsEdition, current, same, admin, needsEdition, current, same, confirmed, "missing")
        val review = api.heldReview()
        val options = api.heldEditions(review.entries.single())
        val match = api.heldPlan(options, options.choices.single())
        assertFalse(match.overrideNeeded)
        val outcome = api.applyHeldPlan(review, match, setOf(3L), false)
        assertTrue(outcome.startsWith("Edition saved."))
        assertEquals(10, calls.size)
        assertTrue(calls[8].url.encodedPath.endsWith("/edition/confirm"))
        assertEquals("POST", calls[8].method)
    }

    @Test fun recheckRejectsDuplicateOrUnrelatedReceipts() = runBlocking {
        val item = """{"entry_id":8,"file_id":3,"status":"imported"}"""
        val api = session(me, page, me, page, """{"results":[$item,$item]}""",
            me, page, """{"results":[{"entry_id":8,"file_id":4,"status":"imported"}]}""")
        val review = api.heldReview()
        repeat(2) { assertTrue(runCatching { api.recheckHeld(review) }.exceptionOrNull() is RequestChanged) }
    }

    @Test fun bulkAndAlbumUseDifferentIDs() = runBlocking {
        val api = session(me, page, me, page, """{"results":[{"entry_id":8,"file_id":3,"status":"imported"}]}""",
            me, page, """{"success":true}""")
        val review = api.heldReview()
        assertEquals("1 imported · 0 still held · 0 failed", api.recheckHeld(review))
        assertEquals("[8]", posted().getJSONArray("entry_ids").toString())
        api.applyHeld(review, review.entries.single(), setOf(4), HeldAction.Album)
        assertEquals("/path/api/v3/requests/tracks/$group/from-album", calls.last().url.encodedPath)
    }
}
