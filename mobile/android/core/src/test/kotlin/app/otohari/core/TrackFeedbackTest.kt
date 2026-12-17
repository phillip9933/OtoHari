package app.otohari.core

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackFeedbackTest {
    @get:Rule val temp = TemporaryFolder()
    private val rating = FeedbackField.Rating
    private val favorite = FeedbackField.Favorite

    @Test fun playerHeartRequiresKnownStateAndCurrentSong() {
        assertNull(PlaybackMark("a", favorite, null).target("a"))
        assertEquals(1, PlaybackMark("a", favorite, 0).target("a"))
        val pending = PlaybackMark("a", favorite, 1, FeedbackState.Waiting)
        assertEquals(0, pending.target("a"))
        assertNull(pending.target("b"))
        assertNull(pending.target(null))
        assertNull(pending.copy(state = FeedbackState.Blocked).target("a"))
    }

    @Test fun playerStarsClearOnlyOnRepeatAndCompactKeyOpensDetails() {
        val mark = PlaybackMark("a", rating, 4)
        assertEquals(0, mark.target("a", 4))
        assertEquals("Clear rating", mark.label(4))
        assertEquals(2, mark.target("a", 2))
        assertEquals(5, mark.copy(value = 0).target("a", 5))
        assertNull(mark.target("a"))
        assertNull(mark.target("a", 6))
        assertNull(mark.target("b", 4))
        assertNull(mark.copy(value = null).target("a", 2))
    }

    @Test fun coldStartKeepsSeparateFieldsAndOnlyLatestChoice() {
        val folder = temp.newFolder()
        val disk = OfflineLibrary(folder)
        disk.updateFeedback { it.editing("a", favorite, 1).editing("a", rating, 5).editing("a", rating, 3) }
        val restarted = OfflineLibrary(folder)
        val restored = restarted.loadFeedback()
        assertEquals("♥  ★★★", restored.summary("a"))
        assertEquals(2, restored.batch(false).size)
        assertTrue(OfflineLibrary(temp.newFolder()).loadFeedback().outstanding.isEmpty())
        restarted.clear()
        assertTrue(OfflineLibrary(folder).loadFeedback().outstanding.isEmpty())
    }

    @Test fun staleGetsAndAcksCannotOverwriteNewerEdits() {
        val old = FeedbackLedger().editing("a", rating, 1).outstanding.single()
        val ledger = FeedbackLedger().editing("a", rating, 1)
        val edit = ledger.outstanding.single()
        assertSame(ledger, ledger.settled(old, true))
        assertSame(ledger, ledger.observed("a", rating, 0, null))
        assertSame(ledger, ledger.observed("a", rating, 0, edit))
        val ok = ledger.settled(edit, true)
        assertSame(ok, ok.observed("a", rating, 0, edit))
        val live = ok.observed("a", rating, 0, ok["a", rating])
        assertEquals("", live.summary("a"))
        val blocked = ledger.settled(edit, false)
        assertTrue(blocked.batch(false).isEmpty())
        assertEquals(1, blocked.batch(true).size)
        assertTrue(blocked.settled(blocked.batch(true).single(), true).outstanding.isEmpty())
        assertEquals(0, blocked.editing("a", rating, 0).batch(false).single().value)
    }

    @Test fun corruptAndFutureDataNeverOverwritten() {
        val folder = temp.newFolder()
        val file = File(folder, "feedback.json")
        val valid = FeedbackLedger().editing("a", rating, 5).encode().decodeToString()
        for (invalid in listOf("{}", valid.replace("\"version\":1", "\"version\":2"),
                valid.replace("\"value\":5", "\"value\":6"), valid.replace("\"id\":\"a\"", "\"id\":\"../x\""))) {
            file.writeText(invalid)
            assertTrue(runCatching { OfflineLibrary(folder).updateFeedback { it.editing("b", favorite, 1) } }.isFailure)
            assertEquals(invalid, file.readText())
        }
    }

    @Test fun refreshRequiresCompleteFavoritesAndPreservesConcurrentChoices() = runBlocking {
        val before = FeedbackLedger().editing("b", favorite, 0)
        val current = before.editing("a", rating, 2)
        val pages = listOf("a", "b", "b").iterator()
        val session = DroppedNeedle("https://music.example/dn", "phone", { req, _ ->
            val id = pages.next()
            assertEquals("true", req.url.queryParameter("favorites"))
            val next = if (id == "a") ",\"next\":\"next\"" else ""
            Reply(200, """{"total":2,"items":[{"id":"$id","title":"Test","artist_name":"Band","album_id":"album","album_title":"Title"}]$next}""".toByteArray())
        }, { 0L }, {}).Session("test", "phone")
        val updated = current.refreshed(before, mapOf("a" to 5, "b" to 1), session.favoriteIDs())
        assertEquals("♥  ★★", updated.summary("a"))
        assertEquals("★", updated.summary("b"))
        assertEquals(2, updated.outstanding.size)
        assertTrue(runCatching { session.favoriteIDs() }.isFailure)
    }

    @Test fun absolutePutOnlyBlocksPermanentFailuresAndMismatches() = runBlocking {
        var first = true
        val codes = listOf(404, 429, 408, 425, 503, 200, 200, 401).iterator()
        val session = DroppedNeedle("https://music.example/dn", "phone", { request, _ ->
            assertEquals("/dn/api/v3/ratings/track/a", request.url.encodedPath)
            assertEquals("PUT", request.method)
            val code = codes.next()
            if (code == 401) throw SessionExpired()
            val result = if (first) 4 else 0
            if (code == 200) first = false
            Reply(code, """{"kind":"track","item_id":"a","rating":$result}""".toByteArray())
        }, { 0L }, {}).Session("test", "phone")
        val edit = FeedbackLedger().editing("a", rating, 0).outstanding.single()
        assertFalse(session.sendEdit(edit))
        repeat(4) { assertTrue(runCatching { session.sendEdit(edit) }.exceptionOrNull() is IOException) }
        assertFalse(session.sendEdit(edit))
        assertTrue(session.sendEdit(edit))
        assertTrue(runCatching { session.sendEdit(edit) }.exceptionOrNull() is SessionExpired)
    }
}
