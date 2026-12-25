package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GuestDJTest {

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
}
