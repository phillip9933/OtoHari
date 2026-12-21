package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowseTest {
    @Test fun genreThresholdUsesNumericCountAlongsideSearch() {
        val rows = JSONObject("""{"items":[{"name":"Rock","track_count":2},{"name":"Soft Rock","track_count":25},{"name":"Blues","track_count":100}]}""")
        val picks = BrowseSource(Destination.Genres, query = "rock").collections(rows, null).picks
        assertEquals(listOf(2, 25), picks.map { it.genreTrackCount })
        assertEquals("Soft Rock", picks.single { (it.genreTrackCount ?: 0) >= 10 }.pin.title)
    }

    @Test fun waitingForApprovalPreservesSlotsAndSkipsLocalFiles() {
        val page = playlistPage(JSONObject("""{"is_redacted":false,"is_owner":true,"tracks":[
            {"id":"one","place":"waiting","source_type":"local","track_source_id":"blocked","track_name":"Pending","artist_name":"Artist"},
            {"id":"two","place":"on_server","available_sources":["local"],"library_file_id":"shared","local_album_id":"live","album_id":"old"},
            {"id":"three","place":"waiting","source_type":"","album_id":"held"},
            {"id":"four","source_type":"local","track_source_id":"legacy","album_id":"legacyAlbum"}]}"""))
        assertEquals(listOf("shared", "legacy"), page.tracks.map { it.id })
        assertEquals(listOf("live", "legacyAlbum"), page.tracks.map { it.albumId })
        val slots = requireNotNull(page.playlistOrder)
        assertEquals(listOf(0, 2), slots.indices.filter { slots[it] is PlaylistSlot.Missing })
        assertTrue(slots.filterIsInstance<PlaylistSlot.Missing>().all { it.waiting && !it.mayReview && it.sample == null })
    }

    @Test fun missingPlaylistRowsKeepSourcePositionsButNeverBecomeQueueOrDownloadItems() {
        val result = playlistPage(JSONObject("""{"tracks":[
            {"id":"one","source_type":"local","track_source_id":"song"},
            {"id":"gap","track_name":" North ","artist_name":"River","album_name":"Dusk","source_type":"remote","library_file_id":"wrong"},
            {"id":"again","available_sources":["local"],"library_file_id":"song"},
            {"id":"silent","track_name":"Unknown","artist_name":"  "}]}
        """))
        assertEquals(listOf("song", "song"), result.tracks.map { it.id })
        val slots = requireNotNull(result.playlistOrder)
        assertEquals(listOf(0, null, 1, null), slots.map { (it as? PlaylistSlot.Playable)?.queueIndex })
        val gap = slots[1] as PlaylistSlot.Missing
        assertFalse(gap.mayReview)
        assertEquals("Dusk", gap.album)
        assertEquals(CatalogKind.Track, gap.sample?.kind)
        assertEquals("North", gap.sample?.title)
        assertEquals("River", gap.sample?.artist)
        assertNull((slots[3] as PlaylistSlot.Missing).sample)
        assertNull(playlistPage(JSONObject("""{"tracks":[{"source_type":"local","track_source_id":"song"}]}""")).playlistOrder)
        val missing = playlistPage(JSONObject("""{"tracks":[{"track_name":"No file"}]}"""))
        assertTrue(missing.tracks.isEmpty())
        assertEquals(1, missing.playlistOrder?.size)
    }

    @Test fun dailyMixAndShelvesUseLibraryIds() {
        val rows = discoverRows(JSONObject("""{"sections":[
          {"content":{"shape":"mixes","mixes":[{"id":"slot","name":"Mix","tracks":[
            {"title":"One","local_track_id":"a","album":{"local_id":"album","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}},
            {"title":"Remote","local_track_id":null},{"title":"Two","local_track_id":"b","album":{"musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}]}]}},
          {"content":{"shape":"shelf","shelf":{"title":"Try","items":[
            {"kind":"album","title":"Remote","musicbrainz_id":"not-local"},
            {"kind":"album","local_id":"album","title":"An album"},
            {"kind":"artist","local_id":"artist","name":"A"},
            {"kind":"genre","name":"Rock"}]}}},
          {"content":{"shape":"own_shelves","own_shelves":{"never_played":[
            {"album":{"title":"Duplicate","local_id":"album"}},{"album":{"title":"Rare","local_id":"rare"}}]}}},
          {"content":{"shape":"future"}}]}"""))
        assertEquals(listOf("slot", "album", "artist", "Rock", "rare"), rows.map { it.pin.id })
        assertEquals(listOf("a", "b"), rows.first().tracks.map { it.id })
        assertEquals(listOf("album", "/art/group:22222222-2222-4222-8222-222222222222"), rows.first().tracks.map { it.artworkId })
        val selected = requireNotNull(rows.first().dailyMixPage)
        assertEquals(rows.first().tracks, selected.tracks)
        assertEquals(listOf(0, null, 1), selected.mix?.entries?.map { it.queueIndex })
        assertNull(Pick(rows.first().pin, "Pinned").dailyMixPage)
        assertFalse(Pins.encode(listOf(rows.first().pin)).contains("One"))
    }

    @Test fun preservePlaylistDuplicatesWithoutSubstitutingExternalIds() {
        val result = playlistTracks(JSONObject("""{"tracks":[
            {"source_type":"local","track_source_id":"a"},
            {"source_type":"remote","track_source_id":"external","library_file_id":"bad"},
            {"available_sources":["local"],"library_file_id":"b"},
            {"source_type":"local","library_file_id":"a"}]}"""))
        assertEquals(listOf("a", "b", "a"), result.map { it.id })
        assertTrue(playlistRows(JSONObject("""{"playlists":[{"id":"x","is_redacted":true,"name":"secret"}]}""")).isEmpty())
    }

    @Test fun pinOrderAndIdentity() {
        val album = Pin(Kind.Album, "same", "My album")
        val song = Track("same", "Song", "Artist", "My album", "same")
        val saved = Pins.encode(listOf(album, song.pin(), album))
        assertEquals(listOf(album, song.pin()), Pins.decode(saved))
        assertEquals(song, Pins.decode(saved)[1].track())
    }

    @Test fun onlyAudibleTimeCounts() {
        val listen = Listen("id")
        assertNull(listen.sample(0, 0, 100000, false))
        assertEquals(Listen.Kind.Start, listen.sample(10, 0, 100000, true)!!.kind)
        assertTrue(listen.sample(1000, 99000, 100000, false)!!.body.getBoolean("is_paused"))
        assertFalse(listen.sample(200000, 99000, 100000, true)!!.body.getBoolean("is_paused"))
        val stop = listen.sample(201000, 0, 0, false, stop = true, ended = true)!!
        assertEquals(100000, stop.body.getInt("position_ms"))
        assertTrue(stop.body.getBoolean("ignore_scrobble"))
        assertNull(listen.sample(201001, 0, 0, false, stop = true))
    }

    @Test fun audibleMediaTimeUsesPreviousRateAndExcludesPauses() {
        val listen = Listen("fast")
        listen.sample(0, 0, 60000, true, speed = 2f)
        listen.sample(20000, 40000, 60000, false)
        listen.sample(45000, 40000, 60000, true, speed = .5f)
        listen.sample(65000, 50000, 60000, true, speed = 1f)
        val stop = listen.sample(75000, 0, 0, false, stop = true, ended = true)!!
        assertFalse(stop.body.getBoolean("ignore_scrobble"))
        val slow = Listen("slow")
        slow.sample(0, 0, 60000, true, speed = .5f)
        val skipped = slow.sample(60000, 60000, 0, false, stop = true)!!
        assertTrue(skipped.body.getBoolean("ignore_scrobble"))
    }

    @Test fun completeListenAndRepeat() {
        repeat(2) {
            val listen = Listen("same")
            assertEquals(Listen.Kind.Start, listen.sample(0, 0, 20000, true)!!.kind)
            assertEquals(Listen.Kind.Progress, listen.sample(5000, 5000, 20000, true)!!.kind)
            val stop = listen.sample(20000, 0, 0, false, stop = true, ended = true)!!
            assertFalse(stop.body.getBoolean("ignore_scrobble"))
        }
    }
}
