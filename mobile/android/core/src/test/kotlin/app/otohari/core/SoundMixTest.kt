package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SoundMixTest {
    private fun song(id: String, artist: String = "Band", album: String = id, title: String = "Live") =
        Track(id, id, artist, title, album)
    private val seed = song("s")

    @Test fun addThreeSkipsAlreadyQueuedAndDuplicateMatchesBeforeCounting() {
        val queue = listOf(song("1"), song("2"), song("3"))
        val matches = queue + listOf(song("4"), song("4"), song("5"), song("6"), song("7"))
        assertEquals(listOf("4", "5", "6"), unqueuedMixTracks(matches, queue, 3).map { it.id })
        assertEquals(4, unqueuedMixTracks(matches, queue).size)
    }

    @Test fun soundPatternsRespectOrderAndPriorPicks() = runBlocking {
        val rows = listOf(seed, song("1"), song("2", " band "), song("3", "B"), song("4", "B"), song("5", "C"), song("3"))
        suspend fun ids(mode: SoundPattern, queue: List<Track> = emptyList()) =
            neighbours(mode, seed, queue) { rows }.joinToString("") { it.id }
        assertEquals("12345", ids(SoundPattern.Close))
        assertEquals("13524", ids(SoundPattern.Artists))
        assertEquals("345", ids(SoundPattern.Detour))
        assertEquals("15243", ids(SoundPattern.Contrast))
        assertEquals("5243", ids(SoundPattern.Contrast, listOf(seed, song("1"))))
        val albums = neighbours(SoundPattern.Albums, seed, listOf(song("q", "Ａrtist", ""))) {
            listOf(song("1", album = "s"), song("2"), song("3", album = ""),
                song("4", "artist"), song("5", "Artist", "other", "New"))
        }
        assertEquals(listOf("2", "5"), albums.map { it.id })
    }

    @Test fun trailFollowsEveryThirdSongAndStopsAtFourHops() = runBlocking {
        val anchors = mutableListOf<String>()
        val tracks = neighbours(SoundPattern.Trail, seed, emptyList()) { id ->
            anchors += id
            (1..20).map { song(it.toString()) }
        }
        assertEquals(listOf("s", "3", "6", "9"), anchors)
        assertEquals(12, tracks.distinct().size)
    }

    @Test fun newDjModesSupportTwofersDeepCutsAndSlowDrift() = runBlocking {
        val pool = listOf(
            song("1", "A"), song("2", "A"), song("3", "A"),
            song("4", "B"), song("5", "B"), song("6", "C")
        )
        val twofers = neighbours(SoundPattern.Twofer, seed, emptyList()) { pool }
        assertEquals(listOf("1", "2", "4", "5", "6", "3"), twofers.map { it.id })

        val deepPool = (1..15).map { song(it.toString()) }
        val deep = neighbours(SoundPattern.DeepCuts, seed, emptyList()) { deepPool }
        assertEquals((6..15).map { it.toString() }, deep.map { it.id })
        val smallDeep = neighbours(SoundPattern.DeepCuts, seed, emptyList()) { listOf(song("1"), song("2"), song("3")) }
        assertEquals(listOf("1", "2", "3"), smallDeep.map { it.id })

        val driftAnchors = mutableListOf<String>()
        val drifted = neighbours(SoundPattern.Drift, seed, emptyList()) { id ->
            driftAnchors += id
            (1..10).map { song(it.toString()) }
        }
        assertEquals(listOf("s", "1", "2", "3", "4", "5"), driftAnchors)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), drifted.map { it.id })
    }

    @Test fun voteHistoryIsBoundedAndReversible() {
        var station = Station(requireNotNull(seed.soundRadio))
        repeat(51) { station = station.voting(it.toString(), StationVote.More) }
        assertEquals(50, station.more.size)
        assertEquals("1", station.more.first())
        station = station.voting("50", StationVote.Less)
        assertEquals(listOf("50"), station.less)
        assertFalse("50" in station.more)
        val request = station.request((1..501).map { song(it.toString()) })
        assertEquals("2", request.getJSONArray("station_tracks").getJSONObject(0).getString("local_track_id"))
        assertEquals(500, request.getJSONArray("station_tracks").length())
    }
}
