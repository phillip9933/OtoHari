package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryCurationTest {
    @Test fun changeEditionPlanApplyUndoResetAndRecycleBinWorkEndToEnd() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val api = DroppedNeedle("https://example.test/dn", "client", { req, _ ->
            val path = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            calls += req.method to path
            when {
                req.method == "GET" && path.endsWith("/me") ->
                    Reply(200, """{"id":"u1","role":"admin"}""".toByteArray())
                req.method == "GET" && path.endsWith("/library/albums/a1/edition") ->
                    Reply(200, """{"album_id":"a1","state":"unconfirmed","identity_revision":4,"release_mbid":"11111111-1111-1111-1111-111111111111","can_undo":false}""".toByteArray())
                req.method == "GET" && path.contains("/library/albums/a1/edition/plan") ->
                    Reply(200, """{"album_id":"a1","title":"Night Signals","artist_name":"Mira","is_current":false,"kept_count":9,"missing_count":1,"extra_count":0,"duplicate_count":0,"other_version_count":0,"files":[{"local_track_id":"t1"}]}""".toByteArray())
                req.method == "PUT" && path.endsWith("/library/albums/a1/edition") ->
                    Reply(200, """{"status":{"album_id":"a1","state":"chosen","identity_revision":5,"release_mbid":"22222222-2222-2222-2222-222222222222","can_undo":true}}""".toByteArray())
                req.method == "POST" && path.endsWith("/library/albums/a1/edition/undo") ->
                    Reply(200, """{"status":{"album_id":"a1","state":"unconfirmed","identity_revision":6,"release_mbid":"11111111-1111-1111-1111-111111111111","can_undo":false}}""".toByteArray())
                req.method == "DELETE" && path.contains("/library/albums/a1/edition?expected_identity_revision=6") ->
                    Reply(200, """{"status":{"album_id":"a1","state":"unconfirmed","identity_revision":7,"can_undo":false}}""".toByteArray())
                req.method == "GET" && path.endsWith("/library/tracks/t1") ->
                    Reply(200, """{"id":"t1","row_revision":12}""".toByteArray())
                req.method == "DELETE" && path.contains("/library/tracks/t1?expected_revision=12&delete_file=true") ->
                    Reply(200, """{"removal_id":"rem-9","album_id":"a1","removed_track_ids":["t1"]}""".toByteArray())
                req.method == "POST" && path.endsWith("/library/albums/a1/removals/rem-9/put-back") ->
                    Reply(200, """{"restored":1}""".toByteArray())
                else -> Reply(404, byteArrayOf())
            }
        }, { 0L }, {}).Session("token", "phone")

        assertTrue(api.libraryPermissions().isAdmin)
        val status = requireNotNull(api.albumEditionStatus("a1"))
        assertTrue(status.canConfirm)
        val plan = api.albumEditionPlan(status, "22222222-2222-2222-2222-222222222222")
        assertFalse(plan.overrideNeeded)
        assertTrue(plan.summary.contains("9 kept"))

        val applied = api.applyAlbumEdition(plan)
        assertEquals("chosen", applied.status?.state)
        assertEquals(true, applied.status?.canUndo)

        val undone = api.undoAlbumEdition(requireNotNull(applied.status))
        assertEquals(6L, undone.identityRevision)
        val reset = api.resetAlbumEdition(undone)
        assertEquals(7L, reset.identityRevision)

        val receipt = api.removeLibraryTrack(Track("t1", "Song One", "Mira", "Night Signals", "a1"))
        assertEquals("rem-9", receipt.removalId)
        assertEquals(listOf("t1"), receipt.removedTrackIds)
        assertTrue(api.putBackRemoval(receipt).contains("Restored"))
    }

    @Test fun otherListenersRequireExplicitAdminConfirmationWithTheSameRevision() = runBlocking {
        var role = "trusted"
        var revision = 12
        val deletes = mutableListOf<String?>()
        val api = DroppedNeedle("https://example.test/dn", "client", { req, _ ->
            when {
                req.url.encodedPath.endsWith("/me") -> Reply(200, """{"id":"u","role":"$role"}""".toByteArray())
                req.method == "GET" -> Reply(200, """{"id":"t","row_revision":$revision}""".toByteArray())
                else -> {
                    val all = req.url.queryParameter("for_everyone")
                    deletes += all
                    if (all == "true") Reply(204, byteArrayOf())
                    else Reply(409, """{"error":{"code":"OTHERS_HAVE_IT"}}""".toByteArray())
                }
            }
        }, { 0L }, {}).Session("token", "phone")
        val song = Track("t", "Song", "Mira", "Record", "a")
        val trusted = runCatching { api.removeLibraryTrack(song) }.exceptionOrNull() as SharedRemoval
        assertFalse(trusted.canConfirm)
        role = "admin"
        assertTrue(runCatching { api.removeLibraryTrack(song, trusted) }.exceptionOrNull() is RequestChanged)
        val confirmation = runCatching { api.removeLibraryTrack(song) }.exceptionOrNull() as SharedRemoval
        assertTrue(confirmation.canConfirm)
        revision++
        assertTrue(runCatching { api.removeLibraryTrack(song, confirmation) }.exceptionOrNull() is RequestChanged)
        revision--
        api.removeLibraryTrack(song, confirmation)
        assertTrue(runCatching { api.removeLibraryTrack(song, confirmation) }.exceptionOrNull() is RequestChanged)
        assertEquals(listOf(null, null, "true"), deletes)
    }

    @Test fun standardUserCannotDeleteTrackOrAlbum() = runBlocking {
        val api = DroppedNeedle("https://example.test/dn", "client", { _, _ ->
            Reply(200, """{"id":"u2","role":"user"}""".toByteArray())
        }, { 0L }, {}).Session("token", "phone")

        assertFalse(api.libraryPermissions().canCurate)
        assertTrue(runCatching { api.removeLibraryTrack(Track("t1", "Song", "A", "B", "a1")) }.isFailure)
        assertTrue(runCatching { api.removeLibraryAlbum("a1", "Album", stopWanted = true) }.isFailure)
    }
}
