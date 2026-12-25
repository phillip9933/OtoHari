package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class MediaPolishTest {

    @Test
    fun freshInstallDefaultEnables2GiBPlaybackCacheWhilePreservingDefaultConstructor() {
        val legacyDefault = DownloadPolicy()
        assertFalse(legacyDefault.cachePlayback)
        assertEquals(512, legacyDefault.cacheMiB)

        val fresh = DownloadPolicy.freshInstallDefault()
        assertTrue(fresh.cachePlayback)
        assertEquals(2048, fresh.cacheMiB)
        assertEquals(2048L * 1048576L, fresh.cacheBytes)
        assertTrue(fresh.unmetered)

        val roundTrip = DownloadIndex.decode(DownloadIndex(policy = fresh).encode()).policy
        assertEquals(fresh, roundTrip)
    }

    @Test
    fun downloadRingFractionHandlesActivePartialAndCompleteStates() {
        assertNull(computeDownloadRingState(savedCount = 0, totalCount = 0))
        assertNull(computeDownloadRingState(savedCount = 0, totalCount = 10))

        val activeFirst = computeDownloadRingState(savedCount = 0, totalCount = 4, activeTrackProgress = 0.5f)
        assertNotNull(activeFirst)
        assertFalse(activeFirst!!.complete)
        assertTrue(activeFirst.active)
        assertEquals(0.125f, activeFirst.fraction, 0.001f)

        val activeLater = computeDownloadRingState(savedCount = 3, totalCount = 4, activeTrackProgress = 0.5f)!!
        assertFalse(activeLater.complete)
        assertTrue(activeLater.active)
        assertEquals(0.875f, activeLater.fraction, 0.001f)

        val partialOffline = computeDownloadRingState(savedCount = 3, totalCount = 10)!!
        assertFalse(partialOffline.complete)
        assertFalse(partialOffline.active)
        assertEquals(0.3f, partialOffline.fraction, 0.001f)

        val complete = computeDownloadRingState(savedCount = 10, totalCount = 10)!!
        assertTrue(complete.complete)
        assertFalse(complete.active)
        assertEquals(1f, complete.fraction, 0.001f)
    }

    @Test
    fun codecBadgeFormattingCoversLosslessHiResAndLossyFormats() {
        assertNull(formatCodecBadge(format = null, bitDepth = 16, sampleRate = 44_100))
        assertEquals("FLAC", formatCodecBadge("flac", bitDepth = 16, sampleRate = 44_100, compact = true))
        assertEquals("ALAC", formatCodecBadge("alac", bitDepth = 16, sampleRate = 44_100, compact = true))
        assertEquals("FLAC · 24-bit", formatCodecBadge("flac", bitDepth = 24, sampleRate = 96_000, compact = true))
        assertEquals("FLAC · 24-bit / 96 kHz", formatCodecBadge("flac", bitDepth = 24, sampleRate = 96_000, compact = false))
        assertEquals("FLAC · 24-bit / 88.2 kHz", formatCodecBadge("flac", bitDepth = 24, sampleRate = 88_200, compact = false))
        assertEquals("FLAC · 24-bit", formatCodecBadge("flac", bitDepth = 24, sampleRate = 44_100, compact = false))
        assertEquals("MP3", formatCodecBadge("mp3", bitrateKbps = 320, compact = true))
        assertEquals("MP3 · 320 kbps", formatCodecBadge("mp3", bitrateKbps = 320, compact = false))
        assertEquals("24-bit", formatCodecBadge(format = null, bitDepth = 24, compact = true))

        val albumTracks = listOf(
            Track("1", "One", "Artist", "Album", "alb", format = "flac", sourceAudio = SourceAudio(96_000, 24, null, 2, 40_000_000L)),
            Track("2", "Two", "Artist", "Album", "alb", format = "flac", sourceAudio = SourceAudio(96_000, 24, null, 2, 42_000_000L))
        )
        assertEquals("FLAC · 24-bit", formatCodecBadge(albumTracks, compact = true))
        assertEquals("FLAC · 24-bit / 96 kHz", formatCodecBadge(albumTracks, compact = false))
    }
}
