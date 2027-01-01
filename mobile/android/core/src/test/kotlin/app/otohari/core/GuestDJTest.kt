package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class GuestDJTest {
    @Test fun mixLanguageNeverChangesSavedModeKeys() {
        val modes = GuestDJMode.entries
        assertEquals(listOf("off", "twofer", "stretch", "deep_cuts", "artist_mix", "offline_local", "bridge", "freeze", "scout"), modes.map { it.key })
        for (language in AppLanguage.entries) {
            assertEquals(modes.size, modes.map { it.label(language) }.toSet().size)
            for (mode in modes) {
                assertTrue(mode.label(language).isNotBlank())
                assertTrue(mode.description(language).isNotBlank())
                assertEquals(mode, GuestDJMode.restore(mode.key))
                if (language != AppLanguage.en) {
                    assertNotEquals(mode.label, mode.label(language))
                    assertNotEquals(mode.description, mode.description(language))
                }
            }
        }
    }


    private fun song(
        id: String,
        artist: String = "Artist A",
        album: String = "Album 1",
        albumId: String = "alb-$album",
        artistId: String? = "art-${artist.lowercase().replace(" ", "-")}",
        genre: String? = "Indie",
        trackNumber: Int? = 1,
        artistMbid: String? = null
    ) = Track(
        id = id,
        title = "Track $id",
        artist = artist,
        album = album,
        albumId = albumId,
        seed = RadioSeed(artistMbid, null, null, genre),
        trackNumber = trackNumber,
        artistId = artistId
    )

    private fun boundary(
        queue: List<Track>, order: UpcomingOrder = UpcomingOrder(queue.size),
        index: Int = 0, mode: GuestDJMode = GuestDJMode.Stretch, occurrence: Long = 2,
        queueID: Long = 1, repeatMode: Int = 0, paging: Boolean = false,
        injected: Set<String> = emptySet(), offlineOnly: Boolean = false
    ) = GuestDJBoundary.capture(mode, queueID, occurrence, queue, index, order, injected,
        repeatMode, paging, offlineOnly)

    @Test
    fun queueMixLeavesAlbumRunsAndExplicitPicksIntact() {
        val first = song("one", trackNumber = 8)
        val second = song("two", trackNumber = 9)
        val other = song("three", album = "Other")
        val tracks = listOf(first, second, other)
        for (mode in GuestDJMode.entries.filter { it.active }) {
            assertNull(boundary(tracks, mode = mode))
            assertNull(boundary(listOf(first, second.copy(trackNumber = 1, discNumber = 2)), mode = mode))
            assertNotNull(boundary(tracks, index = 1, mode = mode))
        }
        val shuffled = UpcomingOrder(3).toggle(0) { it }!!.first
        assertNotNull(boundary(tracks, shuffled))
        val separated = listOf(first, other, second)
        val manual = UpcomingOrder(2).inserted(1, 1, true)
        assertNull(boundary(separated, manual))
        assertNull(boundary(separated, manual.moved(1, 2)))
        assertNull(boundary(separated, UpcomingOrder(3).moved(2, 1)))
        assertNotNull(boundary(separated, manual.consumed(1), index = 1))
    }

    @Test
    fun queueMixRequiresSameOccurrenceAndNextSongAfterLookup() {
        val songs = listOf(song("one"), song("two", album = "Other"))
        val origin = requireNotNull(boundary(songs))
        assertNull(boundary(songs, index = -1))
        assertNull(boundary(songs, UpcomingOrder(1)))
        assertNull(boundary(songs, mode = GuestDJMode.Off))
        assertNull(boundary(songs, repeatMode = 1))
        assertNull(boundary(songs, index = 1, paging = true))
        assertNotNull(boundary(songs, index = 1))
        assertNull(boundary(songs, injected = setOf("one")))
        assertNull(boundary(songs, injected = setOf("two")))
        assertNull(boundary(listOf(songs.first(), songs.first())))
        assertNotEquals(origin, boundary(songs, occurrence = 3))
        assertNotEquals(origin, boundary(songs, queueID = 4))
        assertNotEquals(origin, boundary(songs, mode = GuestDJMode.Twofer))
        assertNotEquals(origin, boundary(songs, offlineOnly = true))
        assertNotEquals(origin, boundary(songs, repeatMode = 2))
        assertNotEquals(origin, boundary(songs.take(1) + song("late")))
        assertEquals(origin, boundary(songs + song("page")))
    }

    @Test
    fun queueMixFiltersNewlyPagedRecordingsAndFitsTheQueueLimit() {
        val recording = RadioSeed(null, null, "22222222-2222-4222-8222-222222222222", null)
        val tracks = listOf(song("a"), song("b", album = "Other"))
        val origin = requireNotNull(boundary(tracks))
        val page = tracks + List(120) { song("p$it") } + song("original").copy(seed = recording)
        val planned = listOf(song("p100"), song("other-file").copy(seed = recording), song("ok"), song("ok"))
        assertEquals(listOf("ok"), origin.available(planned, page).map { it.id })
        val full = List(QueueSnapshot.RESTORE_LIMIT) { if (it == 0) tracks[0] else tracks[1] }
        assertNull(boundary(full))
        assertEquals(listOf("c"), origin.available(listOf(song("c"), song("d")), full.dropLast(1)).map { it.id })
    }

    @Test
    fun offModeIsAlwaysNoOp() {
        val current = song("c1")
        val pool = GuestDJPool(
            similarTracks = listOf(song("s1", artist = "Other")),
            sameArtistTracks = listOf(GuestDJCandidate(song("a1"))),
            relatedArtistTracks = listOf(GuestDJCandidate(song("r1", artist = "Related"))),
            downloadedLibrary = DownloadedLibrary(listOf(song("d1", artist = "Local")), null, FeedbackLedger())
        )
        val picks = GuestDJPlanner.plan(GuestDJContext(GuestDJMode.Off, current), pool)
        assertTrue(picks.isEmpty())
    }

    @Test
    fun twoferQueuesOneSameArtistTrackAndPreventsLoops() {
        val current = song("c1", artist = "Mira", album = "Dawn", albumId = "alb-dawn")
        val sameAlbum = song("m1", artist = "Mira", album = "Dawn", albumId = "alb-dawn")
        val otherAlbum = song("m2", artist = "Mira", album = "Dusk", albumId = "alb-dusk")
        val otherArtist = song("o1", artist = "Other", album = "Elsewhere")

        val pool = GuestDJPool(
            sameArtistTracks = listOf(
                GuestDJCandidate(otherArtist),
                GuestDJCandidate(sameAlbum),
                GuestDJCandidate(otherAlbum)
            )
        )

        // Prefers different album from current when available.
        val firstPick = GuestDJPlanner.plan(
            GuestDJContext(GuestDJMode.Twofer, current, upcomingQueue = listOf(song("q1", artist = "Next"))),
            pool
        )
        assertEquals(listOf("m2"), firstPick.map { it.id })

        // Does not inject again while playing an injected twofer track.
        val onInjected = GuestDJPlanner.plan(
            GuestDJContext(GuestDJMode.Twofer, otherAlbum, currentWasInjected = true),
            pool
        )
        assertTrue(onInjected.isEmpty())

        // Does not duplicate tracks already in recent, injected, or upcoming window.
        val deduped = GuestDJPlanner.plan(
            GuestDJContext(
                mode = GuestDJMode.Twofer,
                currentTrack = current,
                upcomingQueue = listOf(sameAlbum),
                injectedTrackIds = setOf("m2")
            ),
            pool
        )
        assertTrue(deduped.isEmpty())
    }

    @Test
    fun stretchWeavesOneToTwoSimilarTracksWithStrictDeduplication() {
        val current = song("c1")
        val queued = song("q1", artist = "Other")
        val recent = song("r1", artist = "Recent")
        val injected = song("i1", artist = "Injected")
        val sim1 = song("s1", artist = "Sim A")
        val sim2 = song("s2", artist = "Sim B")
        val sim3 = song("s3", artist = "Sim C")

        val pool = GuestDJPool(
            similarTracks = listOf(current, queued, recent, injected, sim1, sim1, sim2, sim3)
        )

        val picks = GuestDJPlanner.plan(
            GuestDJContext(
                mode = GuestDJMode.Stretch,
                currentTrack = current,
                upcomingQueue = listOf(queued),
                recentTrackIds = setOf(recent.id),
                injectedTrackIds = setOf(injected.id)
            ),
            pool
        )
        assertEquals(listOf("s1", "s2"), picks.map { it.id })

        // Single remaining candidate returns 1 track.
        val singlePick = GuestDJPlanner.plan(
            GuestDJContext(
                mode = GuestDJMode.Stretch,
                currentTrack = current,
                upcomingQueue = listOf(queued),
                recentTrackIds = setOf(recent.id, "s1", "s2"),
                injectedTrackIds = setOf(injected.id)
            ),
            pool
        )
        assertEquals(listOf("s3"), singlePick.map { it.id })

        // Never weaves inside already-injected tracks.
        assertTrue(
            GuestDJPlanner.plan(
                GuestDJContext(GuestDJMode.Stretch, sim1, nextWasInjected = true),
                pool
            ).isEmpty()
        )
    }

    @Test
    fun deepCutsPrefersLesserPlayedUnratedAlbumTracksFromArtistOrGenre() {
        val current = song("c1", artist = "Mira", album = "Hits", albumId = "alb-hits", genre = "Dream Pop")
        val popularHit = song("p1", artist = "Mira", album = "Deep LP", albumId = "alb-lp", genre = "Dream Pop")
        val ratedTrack = song("r1", artist = "Mira", album = "Deep LP", albumId = "alb-lp", genre = "Dream Pop")
        val deepCut = song("d1", artist = "Mira", album = "Deep LP", albumId = "alb-lp", genre = "Dream Pop", trackNumber = 7)
        val genreDeepCut = song("g1", artist = "Another", album = "Side B", albumId = "alb-sideb", genre = "Dream Pop")
        val unrelatedGenre = song("u1", artist = "Metal", album = "Loud", albumId = "alb-loud", genre = "Metal")

        val pool = GuestDJPool(
            sameArtistTracks = listOf(
                GuestDJCandidate(popularHit, playCount = 25, rating = 0, favorited = true),
                GuestDJCandidate(ratedTrack, playCount = 1, rating = 5, favorited = false),
                GuestDJCandidate(deepCut, playCount = 0, rating = 0, favorited = false)
            ),
            genreTracks = listOf(
                GuestDJCandidate(unrelatedGenre, playCount = 0, rating = 0, favorited = false),
                GuestDJCandidate(genreDeepCut, playCount = 0, rating = 0, favorited = false)
            )
        )

        val pick1 = GuestDJPlanner.plan(GuestDJContext(GuestDJMode.DeepCuts, current), pool)
        assertEquals(listOf("d1"), pick1.map { it.id })

        // After deepCut is injected, falls through to next least-played/unrated or genre match without duplicating.
        val pick2 = GuestDJPlanner.plan(
            GuestDJContext(
                mode = GuestDJMode.DeepCuts,
                currentTrack = current,
                injectedTrackIds = setOf("d1"),
                recentTrackIds = setOf("p1", "r1")
            ),
            pool
        )
        assertEquals(listOf("g1"), pick2.map { it.id })
    }

    @Test
    fun artistMixBlendsCurrentArtistAndCloselyRelatedArtists() {
        val current = song("c1", artist = "Mira")
        val same1 = song("m1", artist = "Mira", album = "LP2", albumId = "alb-lp2")
        val rel1 = song("x1", artist = "Echoes", album = "Night")
        val rel2 = song("x2", artist = "Kite", album = "Wind")

        val pool = GuestDJPool(
            sameArtistTracks = listOf(GuestDJCandidate(same1)),
            relatedArtistTracks = listOf(
                GuestDJCandidate(rel2, relatedArtistRank = 1),
                GuestDJCandidate(rel1, relatedArtistRank = 0)
            )
        )

        val evenTurn = GuestDJPlanner.plan(
            GuestDJContext(GuestDJMode.ArtistMix, current, streakCount = 0),
            pool
        )
        assertEquals(listOf("x1", "m1"), evenTurn.map { it.id })

        val oddTurn = GuestDJPlanner.plan(
            GuestDJContext(GuestDJMode.ArtistMix, current, streakCount = 1),
            pool
        )
        assertEquals(listOf("m1", "x1"), oddTurn.map { it.id })

        // Strict deduplication skips already-injected tracks and picks next related artist.
        val nextPick = GuestDJPlanner.plan(
            GuestDJContext(
                mode = GuestDJMode.ArtistMix,
                currentTrack = current,
                injectedTrackIds = setOf("x1", "m1")
            ),
            pool
        )
        assertEquals(listOf("x2"), nextPick.map { it.id })
    }

    @Test fun offlineOnePassPreservesTieBreaksAndFirstCopy() {
        val origin = song("current", artist = "Ａ Band", artistId = null)
        val same = song("same", artist = "a   band", artistId = null)
        val first = song("a", artist = "B", album = "Album 2", trackNumber = 2)
        val tie = first.copy(id = "b")
        val later = first.copy(id = "later", trackNumber = 3)
        val recent = song("recent", artist = "A")
        val pool = GuestDJPool(
            downloadedLibrary = DownloadedLibrary(listOf(recent, same, later, tie, first), null,
                FeedbackLedger(), listOf(recent.id)),
            localCachedTracks = listOf(first.copy(title = "duplicate"))
        )
        val context = GuestDJContext(GuestDJMode.OfflineLocal, origin)
        assertEquals(listOf(first), GuestDJPlanner.plan(context, pool))
        assertEquals(listOf(same), GuestDJPlanner.plan(context.copy(upcomingQueue = listOf(first, tie, later)), pool))
    }

    @Test
    fun offlineLocalUsesOnlyDownloadedAndCachedTracksAndNeverLoops() {
        val current = song("c1", artist = "Mira", genre = "Ambient")
        val onlineOnlyTrack = song("online-1", artist = "Mira", genre = "Ambient")
        val downloadedRecent = song("dl-recent", artist = "Other", genre = "Ambient")
        val downloadedFav = song("dl-fav", artist = "Peer", genre = "Ambient")
        val downloadedOther = song("dl-other", artist = "Third", genre = "Rock")

        val ledger = FeedbackLedger().editing(downloadedFav.id, FeedbackField.Favorite, 1)
        val downloads = DownloadedLibrary(
            songs = listOf(downloadedRecent, downloadedFav, downloadedOther),
            index = null,
            feedback = ledger,
            played = listOf(downloadedRecent.id)
        )

        // Deliberately populate online pools; OfflineLocal must ignore them.
        val pool = GuestDJPool(
            similarTracks = listOf(onlineOnlyTrack),
            sameArtistTracks = listOf(GuestDJCandidate(onlineOnlyTrack)),
            relatedArtistTracks = listOf(GuestDJCandidate(onlineOnlyTrack)),
            genreTracks = listOf(GuestDJCandidate(onlineOnlyTrack)),
            downloadedLibrary = downloads
        )

        val pick1 = GuestDJPlanner.plan(GuestDJContext(GuestDJMode.OfflineLocal, current), pool)
        assertEquals(listOf(downloadedFav.id), pick1.map { it.id })

        // Simulate advancing through all local tracks without ever looping.
        val seen = mutableSetOf(current.id)
        val order = mutableListOf<String>()
        repeat(5) {
            val picked = GuestDJPlanner.plan(
                GuestDJContext(GuestDJMode.OfflineLocal, current, injectedTrackIds = seen),
                pool
            )
            if (picked.isNotEmpty()) {
                val id = picked.single().id
                assertFalse("Track $id should never be injected twice", id in seen)
                seen += id
                order += id
            }
        }
        assertEquals(listOf(downloadedFav.id, downloadedOther.id, downloadedRecent.id), order)
        assertFalse(onlineOnlyTrack.id in order)
    }

    @Test
    fun offlineLocalAndOfflineSessionMakeZeroNetworkCalls() = runBlocking {
        val networkCalls = mutableListOf<String>()
        val dn = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            networkCalls += call.url.encodedPath
            Reply(500, byteArrayOf())
        }, { 0L }, {})
        val session = dn.Session("token", "Phone")
        val localTrack = song("dl-1", artist = "Local Band", genre = "Ambient")
        val library = DownloadedLibrary(listOf(localTrack), null, FeedbackLedger())

        // OfflineLocal mode makes zero network calls even while session is online.
        val localPool = GuestDJSource.loadPool(session, GuestDJMode.OfflineLocal, song("c1"), library)
        assertTrue(networkCalls.isEmpty())
        assertEquals(listOf(localTrack), localPool.downloadedLibrary?.saved)

        // When session.offlineOnly is true, even network DJ modes make zero network calls.
        session.offlineOnly = true
        val fallbackPool = GuestDJSource.loadPool(session, GuestDJMode.Stretch, song("c1"), library)
        assertTrue(networkCalls.isEmpty())
        assertEquals(listOf(localTrack), fallbackPool.downloadedLibrary?.saved)
    }

    @Test
    fun modeRestoreRoundTripsAllKeys() {
        for (mode in GuestDJMode.entries) {
            assertEquals(mode, GuestDJMode.restore(mode.key))
        }
        assertEquals(GuestDJMode.Off, GuestDJMode.restore(null))
        assertEquals(GuestDJMode.Off, GuestDJMode.restore("unknown_mode"))
    }

    @Test
    fun noMixInterruptsConsecutiveAlbumTracks() {
        val current = song("one", trackNumber = 1)
        val next = song("two", trackNumber = 2)
        for (mode in GuestDJMode.entries.filter { it.active }) {
            assertFalse(mode.allowsBoundary(current, next))
            assertTrue(mode.allowsBoundary(current, song("other", album = "Elsewhere")))
        }
        assertTrue(GuestDJMode.Stretch.allowsBoundary(current, next, shuffled = true))
        assertFalse(GuestDJMode.Bridge.allowsBoundary(current, null))
    }

    @Test
    fun bridgeKeepsAlbumsIntactAndAcceptsOnlyUniquePlayableOwnedTracks() = runBlocking {
        var calls = 0
        val session = DroppedNeedle("https://example.test/dn", "otohari", { call, _ ->
            calls++
            assertEquals("/dn/api/v3/sound/dj/picks", call.url.encodedPath)
            assertEquals("POST", call.method)
            val body = JSONObject(okio.Buffer().also { call.body!!.writeTo(it) }.readUtf8())
            assertEquals("bridge", body.getString("mode"))
            assertEquals("mine", body.getString("view"))
            assertEquals("here", body.getString("current_track_id"))
            assertEquals("there", body.getString("next_track_id"))
            assertFalse(body.getBoolean("include_previews"))
            assertEquals(200, body.getJSONArray("exclude_track_ids").length())
            assertEquals(3, body.getInt("limit"))
            fun row(id: String, kind: String = "local", playable: String = "true") =
                """{"kind":"$kind","track":{"track_id":"$id","title":"T","album_id":"A","place":"yours","playable":$playable}}"""
            val picks = listOf(row("here"), row("there"), row("q201"), row("one"), row("one"),
                row("denied", playable = "false"), row("malformed", playable = "1"),
                row("sample", "discover_preview"), row("external", "discover_youtube"), row("two"))
            Reply(200, """{"mode":"bridge","picks":$picks}""".toByteArray())
        }, { 0L }, {}).Session("token", "Phone")
        suspend fun bridge(next: Track?) = GuestDJSource.serverPicks(
            session, GuestDJMode.Bridge, song("here"), next, null, (0..210).map { "q$it" }
        )
        assertEquals(emptyList<Track>(), bridge(null))
        assertEquals(emptyList<Track>(), bridge(song("same")))
        val next = song("there", album = "Other")
        assertEquals(listOf("one", "two"), bridge(next)?.map { it.id })
        session.offlineOnly = true
        assertEquals(emptyList<Track>(), bridge(next))
        assertEquals(1, calls)
    }

    @Test
    fun serverMixHonorsEmptyResultsOldServersAndPrivateAccess() = runBlocking {
        val seen = mutableListOf<String>()
        val session = DroppedNeedle("https://example.test", "otohari", { call, _ ->
            if (call.url.encodedPath.endsWith("/me")) {
                Reply(200, """{"id":"u","role":"trusted","library_mode":"own","adds_need_approval":false}""".toByteArray())
            } else {
                val body = JSONObject(okio.Buffer().also { call.body!!.writeTo(it) }.readUtf8())
                val mode = body.getString("mode")
                seen += mode
                when (mode) {
                    "deep_cut" -> Reply(404, byteArrayOf())
                    "lineage" -> Reply(200, """{"mode":"lineage","picks":[]}""".toByteArray())
                    "freeze" -> {
                        assertEquals("first", body.getString("anchor_track_id"))
                        Reply(403, byteArrayOf())
                    }
                    "scout" -> {
                        assertEquals("server", body.getString("view"))
                        Reply(200, """{"mode":"scout","picks":[{"kind":"server_track","track":{
                            "track_id":"new","title":"T","album_id":"A","place":"on_server","playable":true}}]}""".toByteArray())
                    }
                    else -> error("Unexpected mode")
                }
            }
        }, { 0L }, {}).Session("token", "Phone")
        suspend fun pick(mode: GuestDJMode) = GuestDJSource.serverPicks(session, mode, song("current"), null, "first", emptyList())
        assertNull(pick(GuestDJMode.DeepCuts))
        assertNull(pick(GuestDJMode.Stretch))
        assertEquals(emptyList<Track>(), pick(GuestDJMode.ArtistMix))
        assertEquals(emptyList<Track>(), pick(GuestDJMode.Freeze))
        assertEquals(emptyList<Track>(), pick(GuestDJMode.Scout))
        session.refreshAccess()
        assertEquals("new", pick(GuestDJMode.Scout)?.single()?.id)
        assertEquals(listOf("deep_cut", "lineage", "freeze", "scout"), seen)
    }
}
