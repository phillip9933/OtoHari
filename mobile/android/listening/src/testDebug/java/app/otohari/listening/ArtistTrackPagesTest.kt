package app.otohari.listening

import app.otohari.core.ArtistSection
import app.otohari.core.BrowsePage
import app.otohari.core.BrowseSource
import app.otohari.core.Destination
import app.otohari.core.Track
import app.otohari.core.TrackPage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistTrackPagesTest {
    @Test fun ratedPreviewSharesOneRatingRequestAcrossWidgets() = runBlocking {
        val query = BrowseSource(Destination.Artists, artistSection = ArtistSection.Rated)
        val songs = List(8) { Track("$it", "Song", "Artist", "Album", "release") }
        val page = BrowsePage(TrackPage(songs, null))
        var reads = 0
        val pages = ArtistTrackPages(this, { page }, { error("Unexpected expiry") }) {
            assertEquals(songs.take(5), it)
            reads++
            emptyMap()
        }
        pages.load(query)
        pages.load(query)
        yield()
        assertEquals(1, reads)
    }

    @Test fun widgetsSharePendingAndSuccessfulReadsButRetryFailures() = runBlocking {
        val query = BrowseSource(Destination.Artists, artistSection = ArtistSection.Popularity)
        val calls = mutableListOf<BrowseSource>()
        val pages = ArtistTrackPages(this, {
            calls += it
            if (calls.size == 1) error("offline")
            BrowsePage()
        }, { error("Unexpected expiry") }, { error("Unexpected ratings") })
        pages.load(query)
        pages.load(query)
        yield()
        assertEquals(listOf(query), calls)
        pages.retry(query)
        pages.retry(query)
        yield()
        pages.load(query)
        yield()
        assertEquals(listOf(query, query), calls)
    }
}
