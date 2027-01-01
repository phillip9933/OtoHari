package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JamTest {
    @Test fun explainsRejectedQueueWithoutEnablingSharing() {
        assertEquals(InterfaceLabel.JamQueueRadio, jamQueueHint(0, true, true))
        assertEquals(InterfaceLabel.JamQueueLarge, jamQueueHint(501, false, true))
        assertEquals(InterfaceLabel.JamQueuePartial, jamQueueHint(10, false, true))
        assertEquals(InterfaceLabel.JamQueueEmpty, jamQueueHint(0, false, false))
        assertEquals(InterfaceLabel.JamQueueUnavailable, jamQueueHint(500, false, false))
    }

    private val calls = mutableListOf<Request>()
    private val me = """{"id":"self"}"""
    private val invite = """{"jam":null,"invites":[{"jam_id":"r1","host_name":"DJ","name":"Night"}]}"""
    private val song = """{"id":"a","title":"Sound","album_id":"b","artist_name":"Band","album_title":"Set"}"""
    private val active = """{"invites":[],"jam":{"id":"r1","revision":3,"name":"Night","songs_wait":true,"members_steer":true,
        "playing":{"song_id":2,"player":"web","is_playing":true},"people":[{"user_id":"self","state":"joined","host":false}],
        "queue":[1,2,3,4],"waiting":[5],"songs":[{"id":2,"track":$song},{"id":4,"track":$song},{"id":5,"track":$song}]}}"""
    private fun session(vararg replies: String): DroppedNeedle.Session {
        var i = 0
        return DroppedNeedle("https://example.test/dn", "otohari", { call, _ ->
            calls += call
            val doc = replies[i++]
            Reply(doc.toIntOrNull() ?: 200, doc.toByteArray())
        }, { 0L }, {}).Session("beta", "Phone")
    }


    private val group = active.replace("""{"user_id":"self"""", """{"id":11,"name":"Alex","user_id":"self"""")
        .replace("""false}]""", """false},{"id":12,"name":"Alex","host":false,"state":"waiting"}]""")
        .replace(""","track":""", ""","added_by":11,"track":""")

    private val hostPage = group.replace("""joined","host":false""", """joined","host":true""")
    private val linkPath = "/share/jam/r1?sig=" + "a".repeat(32)
    private val link = """{"link":{"path":"$linkPath","code":"002345","guests_wait":true,"url":"https://other.example"}}"""
    private val off = """{"link":null}"""

    @Test fun tvReviewRequiresSameServerSessionMatchingCodeAndExplicitDecision() = runBlocking {
        val qr = "https://example.test/dn/connect/device#code=ABC-234"
        val response = """{"user_code":"ABC-234","client_name":"OtoHari TV","device_name":"Lounge","request_id":"bound","replaces_existing":true,"at_limit":false}"""
        val phone = session(response, "204")
        assertTrue(runCatching { phone.reviewDevice(qr.replace("/dn/", "/other/")) }.isFailure)
        assertTrue(calls.isEmpty())
        val consent = requireNotNull(phone.reviewDevice(qr))
        val lookup = calls.single()
        assertEquals("POST", lookup.method)
        assertEquals("Bearer beta", lookup.header("Authorization"))
        assertEquals("https://example.test/dn/api/v3/auth/app-connect/device/request", lookup.url.toString())
        assertTrue(consent.replaces)
        assertEquals("Lounge", consent.name)
        assertTrue(runCatching { session().decideDevice(consent, true) }.isFailure)
        assertEquals(1, calls.size)
        phone.decideDevice(consent, true)
        assertEquals("/dn/api/v3/auth/app-connect/device/decision", calls.last().url.encodedPath)
        val body = JSONObject(Buffer().apply { calls.last().body!!.writeTo(this) }.readUtf8())
        assertTrue(body.getBoolean("approved"))
        assertEquals("bound", body.getString("request_id"))
        assertNull(session("403").reviewDevice(qr))
        assertEquals("Bearer beta", calls.last().header("Authorization"))
        for (failure in listOf("401", "404", "429", "500")) {
            assertTrue(runCatching { session(failure).reviewDevice(qr) }.isFailure)
        }
        assertTrue(runCatching { session(response.replace("ABC-234", "ABC-235")).reviewDevice(qr) }.isFailure)
        val limited = session(response.replace("false", "true"), "204")
        val blocked = requireNotNull(limited.reviewDevice(qr))
        assertTrue(runCatching { limited.decideDevice(blocked, true) }.isFailure)
        limited.decideDevice(blocked, false)
    }

    @Test fun onlyExplicitGuestChangesWriteAndCodeStaysOutsideQR() = runBlocking {
        val session = session(hostPage, me, off, off, hostPage, link, link, link, hostPage, """{"id":"r1"}""", off)
        val page = session.jams()!!
        assertTrue(session.canManageJamGuests(page))
        assertFalse(calls.any { it.url.encodedPath.endsWith("/jam/guests") })
        val closed = session.guestDoor(page)
        assertNull(closed.code)
        assertTrue(calls.all { it.method == "GET" })
        val issued = session.guestDoor(page, DoorChange.Issue, closed)
        assertEquals("https://example.test/dn$linkPath", issued.qr)
        assertEquals("002345", issued.code)
        assertTrue(issued.waiting)
        assertNull(session.guestDoor(page, DoorChange.Disable, issued).code)
        assertEquals(listOf("POST", "DELETE"), calls.filter { it.method != "GET" }.map { it.method })
        assertTrue(calls.all { "sig=" !in it.url.toString() && "002345" !in it.url.toString() })
    }

    @Test fun rejectGuestLinkForDifferentJamAndCodeChangedOnWeb() = runBlocking {
        val session = session(hostPage, me, link.replace("/r1?", "/r2?"), link.replace("002345", "00000x"),
            link, link.replace("002345", "002344"))
        val page = session.jams()!!
        repeat(2) { assertTrue(runCatching { session.guestDoor(page) }.exceptionOrNull() is JamChanged) }
        val before = session.guestDoor(page)
        assertTrue(runCatching { session.guestDoor(page, DoorChange.Issue, before) }.exceptionOrNull() is JamChanged)
        assertTrue(calls.all { it.method == "GET" })
        val other = session(group, me)
        val member = other.jams()!!
        assertFalse(other.canManageJamGuests(member))
        assertFalse(other.canManageJamGuests(page))
        assertTrue(runCatching { other.guestDoor(member) }.exceptionOrNull() is JamChanged)
        assertTrue(runCatching { other.guestDoor(page) }.exceptionOrNull() is JamChanged)
        assertEquals(8, calls.size)
    }

    @Test fun revokeEvenAfterLossOfSharingPermission() = runBlocking {
        val session = session(hostPage, me, "403", "403", hostPage, """{"id":"r1"}""", "403")
        val page = session.jams()!!
        val restricted = session.guestDoor(page)
        assertTrue(restricted.restricted)
        assertTrue(session.guestDoor(page, DoorChange.Disable, restricted).restricted)
        assertEquals(listOf("DELETE"), calls.filter { it.method != "GET" }.map { it.method })
    }

    @Test fun moveDuplicateAndWithdrawByNumber() = runBlocking {
        val moved = group.replace("1,2,3,4", "1,2,4,3").replace("revision\":3", "revision\":4")
        val after = moved.replace("revision\":4", "revision\":5").replace("[5]", "[]")
            .replace(""",{"id":5,"added_by":11,"track":$song}""", "")
        val session = session(group, me, group, me, "{}", moved, me, moved, me, "{}", after, me)
        val page = session.jams()!!
        val jam = page.jam!!
        assertFalse(jam.canRemove(2))
        assertFalse(jam.canRemove(3))
        assertTrue(jam.canRemove(4))
        assertTrue(jam.canRemove(5))
        assertTrue(jam.moves(2).isEmpty())
        assertEquals(listOf(JamAction.Move(3, 4, JamDirection.Later)), jam.moves(3))
        assertEquals("Alex", jam.upcoming.last().requester?.name)
        val next = session.changeJam(page, jam.moves(4).single())
        assertEquals(listOf(2L, 4L, 3L), next.jam!!.upcoming.map { it.id })
        assertEquals("/dn/api/v3/jam/songs/place", calls[4].url.encodedPath)
        val body = JSONObject(Buffer().also { calls[4].body!!.writeTo(it) }.readUtf8())
        assertEquals(2, body.getInt("after"))
        assertEquals("[4]", body.getJSONArray("song_ids").toString())
        val result = session.changeJam(next, JamAction.Remove(5))
        assertTrue(result.jam!!.waiting.isEmpty())
        assertEquals("DELETE", calls[9].method)
        assertEquals("""{"song_ids":[5]}""", Buffer().also { calls[9].body!!.writeTo(it) }.readUtf8())
    }

    @Test fun hostManagesOnlySelectedGuest() = runBlocking {
        val host = group.replace("""joined","host":false""", """joined","host":true""")
        val admitted = host.replace("revision\":3", "revision\":4").replace("state\":\"waiting", "state\":\"joined")
        val gone = active.replace("revision\":3", "revision\":5").replace("host\":false", "host\":true")
        val session = session(host, me, host, me, "{}", admitted, me, admitted, me, "{}", gone, me)
        val page = session.jams()!!
        val roster = page.jam!!.participants
        assertFalse(roster.first().canDismiss)
        assertTrue(roster.last().canAdmit)
        val next = session.changeJam(page, JamAction.Manage(roster.last(), true))
        val guest = next.jam!!.participants.last()
        assertTrue(guest.canDismiss && !guest.canAdmit)
        session.changeJam(next, JamAction.Manage(guest, false))
        assertEquals(listOf("POST", "DELETE"), calls.filter { it.url.encodedPath == "/dn/api/v3/jam/people/12" }.map { it.method })
    }

    @Test fun rejectSpoofedOwnerStaleMoveAndMissingReadback() = runBlocking {
        val locked = group.replace("members_steer\":true", "members_steer\":false")
            .replace("added_by\":11", "added_by\":99")
        val session = session(group, me, group, me, group, me, locked, me, locked, me, group, me, "{}", group, me)
        val page = session.jams()!!
        val guest = page.jam!!.participants.last()
        val move = page.jam!!.moves(4).single()
        for (action in listOf(JamAction.Manage(guest, true), JamAction.Remove(2), move, JamAction.Remove(5))) {
            assertTrue(runCatching { session.changeJam(page, action) }.exceptionOrNull() is JamChanged)
        }
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(runCatching { session.changeJam(page, move) }.exceptionOrNull() is JamChanged)
        assertEquals(1, calls.count { it.method == "POST" })
    }

    @Test fun followsServerTimeOnlyForJoinedSessionAndBoundsCorrections() = runBlocking {
        val timed = active.replace("\"revision\":3", "\"revision\":3,\"now_ms\":1500")
            .replace("\"song_id\":2", "\"song_id\":2,\"at_ms\":1000,\"position_ms\":3000")
        val later = timed.replace("\"revision\":3", "\"revision\":4").replace("\"song_id\":2", "\"song_id\":4")
        val source = session(timed, me, timed, timed.replace("is_playing\":true", "is_playing\":false"),
            later, timed, timed.replace("\"host\":false", "\"host\":true"), active)
        val page = source.jams()!!
        val jam = source.jams(following = page)!!.jam!!
        assertTrue(jam.canListenAlong)
        assertEquals(listOf("jam", "me", "jam"), calls.map { it.url.pathSegments.last() })
        try { session().jams(following = page); fail("Another account supplied the membership") }
        catch (_: JamChanged) {}
        val sync = JamFollow("r1")
        fun step(snapshot: Jam? = jam, now: Long = 10000, latency: Long = 200, offset: Long = 0,
                 converted: Boolean = false, ended: Boolean = false) =
            sync.next(snapshot, now, latency, offset, true, converted, ended)
        val start = JamMove.Start(jam.upcoming.first().track!!, 3600)
        assertEquals(JamMove.Wait, step(latency = 5001))
        assertEquals(start, step())
        assertEquals(JamMove.Stay, step(now = 12000, offset = 3350))
        assertEquals(JamMove.Stay, step(now = 17000, converted = true))
        assertEquals(JamMove.Stay, step(now = 21000, offset = 1800, converted = true))
        for (tick in 1..3) assertEquals(JamMove.Seek(3600), step(now = 21000L + 2000 * tick))
        assertEquals(JamMove.Stay, step(now = 29000))
        assertEquals(JamMove.Wait, step(source.jams(page)!!.jam))
        assertEquals(start, step(now = 31000))
        assertEquals(JamMove.Stay, step(now = 32000, ended = true))
        assertEquals(start, step(source.jams(page)!!.jam, now = 33000))
        repeat(3) { assertEquals(JamMove.Stop, step(source.jams(page)!!.jam)) }
        assertEquals(JamMove.Stop, step(null))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun eventsOnlyWakeAfterCompleteRelevantFrames() {
        val frames = ":comment\r\nevent: stream.hello\r\n\r\ndata: event: jam_changed\n\nevent: other\n\n" +
            "event:jam_notice\ndata: {}\n\nevent: jam_changed\n\nevent: jam_changed\ndata: unfinished\n"
        var wakes = 0
        readJamEvents(Buffer().writeUtf8(frames), { true }) { wakes++ }
        assertEquals(3, wakes)
        assertThrows(java.io.IOException::class.java) {
            readJamEvents(Buffer().writeUtf8("event: jam_changed\n" + "a".repeat(1048577) + "\n\n"), { true }) { fail() }
        }
    }

    private fun playing(owner: String, revision: Int, id: Int = 2, ask: String? = null,
                        at: Long = 9900, running: Boolean = true): String {
        val doc = JSONObject(active)
        val jam = doc.getJSONObject("jam").put("revision", revision).put("now_ms", 10000)
        jam.getJSONArray("people").getJSONObject(0).put("host", true)
        val line = jam.getJSONObject("playing").put("player", owner).put("song_id", id)
            .put("position_ms", 1000).put("at_ms", 10000).put("is_playing", running)
        if (ask != null) line.put("asked", JSONObject().put("does", ask).put("at_ms", at)
            .put("song_id", id).put("position_ms", 5100))
        return doc.toString()
    }

    @Test fun hostSelectsOnlyPlayableUpcomingOccurrenceWithoutTaking() = runBlocking {
        val source = session(playing("phone", 3), me, "{}", playing("phone", 4, id = 4))
        val page = source.jams()!!
        val host = JamHost(page, "phone")
        suspend fun pick(from: Long, id: Long, song: Long? = 2) =
            host.update(source, page, song, 1000, false, false, true, JamCommand.Select(from, id))
        assertTrue(runCatching { pick(2, 4, null) }.exceptionOrNull() is JamChanged)
        for (id in listOf(1L, 2L, 3L, 5L, 999L)) assertEquals(JamMove.Stay, pick(2, id).move)
        assertEquals(JamMove.Stay, pick(1, 4).move)
        val frame = pick(2, 4)
        assertTrue(frame.move is JamMove.Start)
        assertEquals(4L, frame.page.jam!!.upcoming.first().id)
        val call = calls.single { it.method == "PUT" }
        val body = JSONObject(Buffer().also { call.body!!.writeTo(it) }.readUtf8())
        assertFalse(body.getBoolean("take"))
        assertEquals(4, body.getInt("song_id"))
        assertEquals(0, body.getInt("position_ms"))
    }

    @Test fun hostApprovesOnlyPlayableRequestsThenClearsOnlyUpcoming() = runBlocking {
        val before = hostPage.replace("""[1,2,3,4],"waiting":[5]""", """[1,2],"waiting":[4,3,5]""")
        val approved = before.replace("""[1,2],"waiting":[4,3,5]""", """[1,2,4,5],"waiting":[3]""")
            .replace("revision\":3", "revision\":4")
        val cleared = approved.replace("[1,2,4,5]", "[1,2]").replace("revision\":4", "revision\":5")
            .substringBefore(""",{"id":4,"added_by"""") + "]}}"
        val source = session(before, me, before, me, "{}", approved, me, approved, me, "{}", cleared, me)
        val first = source.jams()!!
        val next = source.changeJam(first, JamAction.ApproveAll(first.jam!!.approvableIDs))
        val last = source.changeJam(next, JamAction.ClearUpcoming(next.jam!!.upNextIDs))
        assertEquals(listOf(2L), last.jam!!.upcoming.map { it.id })
        assertEquals(listOf(3L), last.jam!!.waiting.map { it.id })
        assertEquals(listOf("POST", "DELETE"), calls.filter { it.method != "GET" }.map { it.method })
        for (i in listOf(4, 9)) assertEquals("""{"song_ids":[4,5]}""", Buffer().also { calls[i].body!!.writeTo(it) }.readUtf8())
    }

    @Test fun staleHostActionsAndGuestEscalationDoNotWrite() = runBlocking {
        val source = session(hostPage, me, hostPage, me, hostPage, me,
            hostPage.replace("revision\":3", "revision\":4"), me, group, me, group, me, group, me)
        val page = source.jams()!!
        suspend fun reject(p: JamPage, action: JamAction) {
            assertTrue(runCatching { source.changeJam(p, action) }.exceptionOrNull() is JamChanged)
        }
        reject(page, JamAction.ClearUpcoming(listOf(2, 3, 4)))
        reject(page, JamAction.ApproveAll(listOf(4, 5)))
        reject(page, JamAction.ClearUpcoming(page.jam!!.upNextIDs))
        val guest = source.jams()!!
        reject(guest, JamAction.ClearUpcoming(listOf(3, 4)))
        reject(guest, JamAction.Add(guest.jam!!.upcoming.first().track!!, next = true))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun hostInsertsNewOccurrenceAndRejectsUnchangedQueue() = runBlocking {
        val updated = hostPage.replace("revision\":3", "revision\":4")
        val inserted = updated.replace("[1,2,3,4]", "[1,2,6,3,4]").replace(""""songs":[""", """"songs":[{"id":6,"track":$song},""")
        val source = session(hostPage, me, hostPage, me, "{}", inserted, me, hostPage, me, "{}", updated, me)
        val first = source.jams()!!
        val add = JamAction.Add(first.jam!!.upcoming.first().track!!, next = true)
        assertEquals(6L, source.changeJam(first, add).jam!!.upcoming[1].id)
        assertTrue(JSONObject(Buffer().also { calls[4].body!!.writeTo(it) }.readUtf8()).getBoolean("next"))
        assertTrue(runCatching { source.changeJam(first, add) }.exceptionOrNull() is JamChanged)
        assertEquals(2, calls.count { it.method == "POST" })
    }

    @Test fun hostHonorsFreshRequestsOnlyAndStopsAfterTakeover() = runBlocking {
        val source = session(playing("web", 1, running = false), me, "{}", playing("phone", 2),
            playing("phone", 3, ask = "next", at = 2000), playing("phone", 4, ask = "seek"),
            "{}", playing("phone", 5), playing("phone", 6, ask = "next"), "{}", playing("phone", 7, 4),
            playing("other", 8, 4), playing("other", 8, 4))
        val page = source.jams()!!
        val host = JamHost(page, "phone")
        suspend fun tick(snapshot: JamPage, song: Long? = 2) =
            host.update(source, snapshot, song, 1000, false, false, true, JamCommand.Check)
        assertTrue(tick(page, null).move is JamMove.Start)
        assertEquals(JamMove.Stay, tick(source.jams(page)!!).move)
        assertEquals(JamMove.Seek(5100), tick(source.jams(page)!!).move)
        val skip = tick(source.jams(page)!!)
        assertEquals(4L, skip.page.jam!!.upcoming.first().id)
        assertTrue(skip.move is JamMove.Start)
        try { tick(source.jams(page)!!, 4); fail("Played after another player took over") }
        catch (_: JamChanged) {}
        host.release(source)
        val writes = calls.filter { it.method == "PUT" }.map {
            assertEquals("/dn/api/v3/jam/playing", it.url.encodedPath)
            JSONObject(Buffer().apply { it.body!!.writeTo(this) }.readUtf8())
        }
        assertEquals(listOf(true, false, false), writes.map { it.getBoolean("take") })
        assertEquals(listOf(2, 2, 4), writes.map { it.getInt("song_id") })
        assertEquals(5100, writes[1].getInt("position_ms"))
        assertEquals(9900, writes[2].getInt("answered_at_ms"))
    }

    @Test fun hostRefusesStaleStartAndNeverReclaimsOnFailedReadback() = runBlocking {
        val source = session(playing("web", 1), me, playing("web", 2), "{}", playing("other", 3))
        val page = source.jams()!!
        val stale = JamHost(page)
        val latest = source.jams(page)!!
        for (visit in listOf(stale, JamHost(latest))) {
            try { visit.update(source, latest, null, 0, false, false, false, JamCommand.Check); fail() }
            catch (_: JamChanged) {}
        }
        assertEquals(1, calls.count { it.method == "PUT" })
    }

    @Test fun hostChangesOnlyOneOptionAndCanDeclineARequest() = runBlocking {
        val host = active.replace(""""host":false""", """"host":true""")
        val session = session(host, me, host, me, "{}", host, me, host, me, "{}", host, me)
        val initial = session.jams()!!
        val page = session.changeJam(initial, JamAction.RequireApproval(false))
        assertEquals("PATCH", calls[4].method)
        assertEquals("""{"songs_wait":false}""", Buffer().also { calls[4].body!!.writeTo(it) }.readUtf8())
        session.changeJam(page, JamAction.Decline(5))
        assertEquals("DELETE", calls[9].method)
        assertEquals("/dn/api/v3/jam/songs", calls[9].url.encodedPath)
        assertEquals("""{"song_ids":[5]}""", Buffer().also { calls[9].body!!.writeTo(it) }.readUtf8())
    }

    private val advanced get() = active.replace("\"revision\":3", "\"revision\":4")
    private fun receipt(command: String, offset: Long? = null): String {
        val ask = JSONObject().put("does", command).put("song_id", 2).put("at_ms", 10001)
        if (offset != null) ask.put("position_ms", offset)
        return JSONObject(advanced).getJSONObject("jam").apply { getJSONObject("playing").put("asked", ask) }.toString()
    }

    private fun steering(now: Long = 10000, length: Int = 60): String =
        JSONObject(playing("web", 3)).getJSONObject("jam").apply {
            put("now_ms", now)
            getJSONArray("people").getJSONObject(0).put("host", false)
            getJSONArray("songs").getJSONObject(0).getJSONObject("track").put("duration_seconds", length)
        }.let { JSONObject().put("jam", it).put("invites", org.json.JSONArray()).toString() }

    @Test fun seeksFromRefreshedHostTimeAndChecksReceipt() = runBlocking {
        val fresh = steering(12000)
        val session = session(steering(), me, fresh, me, receipt("seek", 18000), advanced)
        val page = session.jams()!!
        assertEquals(0L, page.jam!!.seekTarget(false))
        assertEquals(16000L, page.jam!!.seekTarget(true))
        session.changeJam(page, JamAction.Seek(true))
        val post = calls.single { it.method == "POST" }
        assertEquals("/dn/api/v3/jam/playing/ask", post.url.encodedPath)
        val ask = JSONObject(Buffer().also { post.body!!.writeTo(it) }.readUtf8())
        assertEquals(18000L, ask.getLong("position_ms"))
        assertEquals("seek", ask.getString("does"))
        assertEquals(2L, ask.getLong("song_id"))
    }

    @Test fun rejectsStaleBusyAndPastEndSeeks() = runBlocking {
        for (doc in listOf(steering(length = 16), playing("web", 3, ask = "seek"),
            steering().replace("web", "app:other"), playing("web", 3, running = false))) {
            val session = session(doc, me, doc, me)
            val page = session.jams()!!
            assertNull(page.jam!!.seekTarget(true))
            assertTrue(runCatching { session.changeJam(page, JamAction.Seek(true)) }.exceptionOrNull() is JamChanged)
        }
        val old = session(playing("web", 3, ask = "seek", at = 5000), me).jams()!!.jam!!
        assertEquals(0L, old.steeringWaitMs)
        val current = session(steering(), me, steering().replace("\"song_id\":2", "\"song_id\":4"), me)
        val before = current.jams()!!
        assertTrue(runCatching { current.changeJam(before, JamAction.Skip(true)) }.exceptionOrNull() is JamChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun competingRequestWithSuccessStatusIsNotOurAnswer() = runBlocking {
        val session = session(steering(), me, steering(), me, receipt("seek", 2300))
        val page = session.jams()!!
        assertTrue(runCatching { session.changeJam(page, JamAction.Seek(false)) }.exceptionOrNull() is JamChanged)
        assertEquals(1, calls.count { it.method == "POST" })
    }

    @Test fun joinsAndAsksByOccurrenceAndReadsBackAfterDelta() = runBlocking {
        val session = session(invite, invite, "{}", active, me, active, me, receipt("next"), advanced)
        val page = session.jams()!!
        val result = session.changeJam(page, JamAction.Answer(page.invites.single(), true))
        assertEquals("/dn/api/v3/jam/invites/r1", calls[2].url.encodedPath)
        val jam = result.jam!!
        assertEquals(listOf("a", null, "a"), jam.upcoming.map { it.track?.id })
        assertEquals(5L, jam.waiting.single().id)
        assertTrue(jam.canSteer)
        session.changeJam(result, JamAction.Skip(true))
        assertEquals("/dn/api/v3/jam/playing/ask", calls[7].url.encodedPath)
        val body = JSONObject(Buffer().also { calls[7].body!!.writeTo(it) }.readUtf8())
        assertEquals(2, body.getInt("song_id"))
        assertEquals("next", body.getString("does"))
        assertTrue(calls.all { it.header("Authorization") == "Bearer beta" })
    }

    @Test fun protectsChangesAndUnavailableServers() = runBlocking {
        val noSteer = active.replace("web", "app:123")
        val session = session("404", noSteer, me, noSteer, me, active.replace("revision\":3", "revision\":4"), me)
        assertNull(session.jams())
        val page = session.jams()!!
        assertFalse(page.jam!!.canSteer)
        assertTrue(runCatching { session.changeJam(page, JamAction.Skip(true)) }.isFailure)
        assertTrue(runCatching { session.changeJam(page, JamAction.Leave) }.exceptionOrNull() is JamChanged)
        assertTrue(runCatching { session().changeJam(page, JamAction.Leave) }.exceptionOrNull() is JamChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun jamPlaylistIsReadOnlyAndKeepsPlayableOccurrencesInOrder() = runBlocking {
        val row = """{"source_type":"local","library_file_id":"a","track_name":"Song","artist_name":"Band"}"""
        val missing = """{"id":"row","source_type":"","album_id":"z","track_name":"Missing"}"""
        val source = Pin(Kind.Playlist, "mix", "Mix", "")
        val host = session("""{"id":"mix","is_owner":true,"tracks":[$row,$missing,$row]}""",
            """{"id":"mix","tracks":[$missing]}""",
            """{"id":"mix","tracks":[${List(501) { row }.joinToString()}]}""")
        val layout = HomeLayout.restore()
        val first = host.jamPlaylist(source, layout)
        assertEquals(listOf("a", "a"), first.queue!!.tracks.map { it.id })
        assertEquals(1, first.unavailable)
        assertFalse(first.limited)
        assertNull(host.jamPlaylist(source, layout).queue)
        val long = host.jamPlaylist(source, layout)
        assertEquals(500, long.queue!!.tracks.size)
        assertTrue(long.limited)
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/playlists/mix") })
    }

    @Test fun smartJamReviewStopsAfterFindingTheFirstSongBeyondTheLimit() = runBlocking {
        fun page(start: Int) = JSONObject().apply {
            for (i in start until start + 200) append("items", JSONObject(song).put("id", "song$i"))
            put("next_cursor", "page" + (start + 200))
        }.toString()
        val host = session(page(0), page(200), page(400))
        val review = host.jamPlaylist(Pin(Kind.Smart, "mix", "Auto", ""), HomeLayout.restore())
        assertTrue(review.limited)
        assertEquals((0 until 500).map { "song$it" }, review.queue!!.tracks.map { it.id })
        assertEquals(listOf(null, "page200", "page400"), calls.map { it.url.queryParameter("cursor") })
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/smart-playlists/mix/tracks") })
    }

    @Test fun jamPlaylistRejectsChangedIdentityAndRedactedLists() = runBlocking {
        val source = Pin(Kind.Playlist, "mix", "Mix", "")
        val host = session("""{"id":"other","tracks":[]}""", """{"id":"mix","is_redacted":true,"tracks":[]}""")
        repeat(2) {
            assertTrue(runCatching { host.jamPlaylist(source, HomeLayout.restore()) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun startUsesOnlyCurrentAndFollowingLibrarySongsPaused() = runBlocking {
        val session = session(invite, invite, "201", active, me)
        val queue = QueueSnapshot(listOf("x", "a", "a").map { Track(it,"Song","Band","Set","b") }, 1, 901, 0, null)
        session.changeJam(session.jams()!!, JamAction.Start(queue))
        val body = JSONObject(Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals("""["a","a"]""", body.getJSONArray("track_ids").toString())
        assertEquals(901, body.getInt("position_ms"))
        assertFalse(body.getBoolean("is_playing"))
    }

    @Test fun companionRestrictionOnlyOffersTheSameServerForReview() = runBlocking {
        val phone = session("""{"device_authorization":true}""", "403")
        val page = requireNotNull(phone.deviceApprovalPage())
        val link = "$page#code=ABC-234"
        assertNull(phone.reviewDevice(link))
        assertEquals(listOf("GET", "POST"), calls.map { it.method })
        assertEquals("https://example.test/dn/api/v3/auth/app-connect/device/request", calls.last().url.toString())
        val body = JSONObject(Buffer().apply { calls.last().body!!.writeTo(this) }.readUtf8())
        assertEquals(setOf("user_code"), body.keySet())
        assertEquals("ABC-234", body.getString("user_code"))
        for (other in listOf(link.replace("/dn", ""), link.replace("example.test", "elsewhere.test"), "$link&next=x"))
            assertTrue(runCatching { phone.reviewDevice(other) }.isFailure)
        assertEquals(2, calls.size)
    }

    @Test fun approvalUsesPublicCapabilityAndOnlyLocalServer() = runBlocking {
        val enabled = """{"device_authorization":true}"""
        val session = session("""{"device_authorization":false}""", enabled, "{}", enabled, "{}", "{}")
        assertEquals("https://example.test/dn/connect/device", session.deviceApprovalPage())
        assertEquals(listOf("otohari-tv", "otohari"), calls.map { it.url.queryParameter("client_id") })
        assertEquals("https://example.test/dn/connect/device", session.deviceApprovalPage())
        assertNull(session.deviceApprovalPage())
        session.offlineOnly = true
        assertNull(session.deviceApprovalPage())
        assertEquals(6, calls.size)
        assertTrue(calls.all { it.header("Authorization") == null })
    }

    @Test fun serverPlaysAreAdminOnlyAndZeroIsDifferentFromUnavailable() = runBlocking {
        val admin = """{"role":"admin"}"""
        val song = Track("id_1", "Song", "Band", "Album", "a")
        val session = session(me, admin, "404", admin, """{"tracks":{}}""", admin, """{"tracks":{"id_1":7}}""")
        assertNull(session.serverPlays(song))
        assertNull(session.serverPlays(song))
        assertEquals(0L, session.serverPlays(song))
        assertEquals(7L, session.serverPlays(song))
        assertEquals(3, calls.count { it.method == "POST" && it.url.encodedPath == "/dn/api/v3/library/play-totals" })
    }

    @Test fun privateProfileStaysLocalAndInvitationListUsesOnlyTheServerDirectory() = runBlocking {
        val privateHost = hostPage.replaceFirst("Alex", "No display name")
            .replace("\"id\":12,", "\"id\":12,\"user_id\":\"pending\",")
            .replace("\"state\":\"waiting\"", "\"state\":\"invited\"")
        val profile = """{"id":"self","display_name":"Sam","email":"hidden@example.test","avatar_url":"https://elsewhere.invalid/picture?v=4"}"""
        val names = """{"users":[{"id":"pending","display_name":"Alex"},{"id":"family","display_name":"Alex"}]}"""
        val session = session(privateHost, profile, privateHost, "image", names)
        val initial = requireNotNull(session.jams())
        val page = requireNotNull(session.jams(following = initial))
        val mine = requireNotNull(page.myProfile)
        assertNull(mine.value(ProfileField.Email))
        val people = requireNotNull(page.jam).participants
        assertEquals("No display name", people.first().name)
        assertEquals("Sam (you)", people.first().label(mine))
        assertEquals("You", people.first().label(null))
        assertEquals("Alex", people.last().label(mine))
        assertEquals("image", session.profilePhoto(mine)?.decodeToString())
        assertEquals("https://example.test/dn/api/v3/users/self/avatar?v=4", calls[3].url.toString())
        assertEquals(listOf("family"), session.jamListeners(page).map { it.id })
        assertEquals("/dn/api/v3/users/directory", calls.last().url.encodedPath)
        assertEquals(5, calls.size)
    }

    @Test fun hostApprovesOneSongAndInvitesOnlyByListenerId() = runBlocking {
        val host = active.replace("host\":false", "host\":true")
        val people = """{"users":[{"id":"self","display_name":"Host"},{"id":"guest","display_name":"Listener"}]}"""
        val session = session(host, me, people, host, me, "{}", host, me, host, me, "{}", host, me)
        val page = session.jams()!!
        val listener = session.jamListeners(page).single()
        assertEquals("guest", listener.id)
        val updated = session.changeJam(page, JamAction.Invite(listener))
        session.changeJam(updated, JamAction.Approve(5))
        assertEquals("/dn/api/v3/jam/invites", calls[5].url.encodedPath)
        assertEquals("/dn/api/v3/jam/songs/place", calls[10].url.encodedPath)
        assertEquals("""{"song_ids":[5]}""", Buffer().also { calls[10].body!!.writeTo(it) }.readUtf8())
    }
}

