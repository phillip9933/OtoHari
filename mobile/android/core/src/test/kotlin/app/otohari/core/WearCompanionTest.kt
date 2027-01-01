package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class WearCompanionTest {
    @Test fun snapshotClampsRatingBoundsQueueAndSanitizesStrings() {
        val longTitle = "A".repeat(250) + "\n\t\u0007"
        val items = (0 until 32).map { i ->
            WearQueueItem(
                id = "track-$i",
                index = i,
                title = "Song $i",
                artist = "Artist $i",
                isCurrent = i == 3,
            )
        }
        val high = WearPlaybackSnapshot(
            trackId = "  t1\n\u0000 ",
            title = longTitle,
            artist = "Artist\tOne",
            album = "Album\r\nOne",
            isPlaying = true,
            positionMs = -250L,
            durationMs = -10L,
            isFavorite = true,
            rating = 9,
            guestDj = "stretch",
            canPrevious = true,
            canNext = true,
            queue = items,
            updatedAtMs = -5L,
        )
        assertEquals("t1", high.trackId)
        assertEquals(WearPlaybackSnapshot.MAX_TEXT_LENGTH, high.title.length)
        assertFalse(high.title.contains('\n'))
        assertFalse(high.title.contains('\u0007'))
        assertEquals("Artist One", high.artist)
        assertEquals("Album One", high.album)
        assertEquals(0L, high.positionMs)
        assertEquals(0L, high.durationMs)
        assertEquals(5, high.rating)
        assertEquals(GuestDJMode.Stretch.key, high.guestDj)
        assertEquals(WearPlaybackSnapshot.MAX_QUEUE_ITEMS, high.queue.size)
        assertEquals("track-24", high.queue.last().id)
        assertEquals(0L, high.updatedAtMs)

        val low = high.copy(rating = -4, guestDj = "nonexistent")
        assertEquals(0, low.rating)
        assertEquals(GuestDJMode.Off.key, low.guestDj)
    }

    @Test fun projectedPositionAndProgressTrackPlaybackClock() {
        val playing = WearPlaybackSnapshot(
            trackId = "t1",
            title = "Song",
            isPlaying = true,
            positionMs = 30_000L,
            durationMs = 120_000L,
            updatedAtMs = 10_000L,
        )
        assertEquals(30_000L, playing.projectedPositionMs(nowMs = 10_000L))
        assertEquals(45_000L, playing.projectedPositionMs(nowMs = 25_000L))
        assertEquals(0.375f, playing.progress(nowMs = 25_000L), 0.0001f)
        assertEquals(120_000L, playing.projectedPositionMs(nowMs = 500_000L))
        assertEquals(1.0f, playing.progress(nowMs = 500_000L), 0.0001f)

        val paused = playing.copy(isPlaying = false)
        assertEquals(30_000L, paused.projectedPositionMs(nowMs = 25_000L))
        assertEquals(0.25f, paused.progress(nowMs = 25_000L), 0.0001f)

        val zeroDuration = playing.copy(durationMs = 0L)
        assertEquals(0f, zeroDuration.progress(nowMs = 25_000L), 0.0001f)
    }

    @Test fun codecRoundTripsSnapshotAndRejectsMalformedPayloads() {
        val original = WearPlaybackSnapshot(
            trackId = "t42",
            title = "Midnight Vinyl",
            artist = "OtoHari Ensemble",
            album = "Side A",
            isPlaying = true,
            positionMs = 42_000L,
            durationMs = 210_000L,
            isFavorite = true,
            rating = 4,
            guestDj = GuestDJMode.DeepCuts.key,
            canPrevious = true,
            canNext = true,
            queue = listOf(
                WearQueueItem("t42", 5, "Midnight Vinyl", "OtoHari Ensemble", isCurrent = true),
                WearQueueItem("t43", 6, "Side B", "OtoHari Ensemble", isCurrent = false),
            ),
            updatedAtMs = 1_700_000_000_000L,
        )
        val encoded = WearCodec.encodeSnapshot(original)
        val decoded = WearCodec.decodeSnapshot(encoded)
        assertEquals(original, decoded)

        assertNull(WearCodec.decodeSnapshot(""))
        assertNull(WearCodec.decodeSnapshot("{not-json"))
        assertNull(WearCodec.decodeSnapshot("""{"version":99,"trackId":"t1"}"""))
        assertNull(WearCodec.decodeSnapshot("x".repeat(WearCodec.MAX_SNAPSHOT_CHARS + 1)))

        val sanitized = WearCodec.decodeSnapshot(
            """{"version":1,"trackId":"t1","title":null,"rating":12,"guestDj":"unknown","queue":[{"id":"","title":"skip"},{"id":"t2","index":-3,"title":"Keep\nClean","artist":"Art"}]}"""
        )
        assertNotNull(sanitized)
        assertEquals("", sanitized!!.title)
        assertEquals(5, sanitized.rating)
        assertEquals(GuestDJMode.Off.key, sanitized.guestDj)
        assertEquals(1, sanitized.queue.size)
        assertEquals("t2", sanitized.queue[0].id)
        assertEquals(0, sanitized.queue[0].index)
        assertEquals("Keep Clean", sanitized.queue[0].title)
    }

    @Test fun codecRoundTripsAllCommandsAndSanitizesInputs() {
        val commands = listOf(
            WearCommand.PlayPause,
            WearCommand.Next,
            WearCommand.Previous,
            WearCommand.ToggleFavorite,
            WearCommand.SetRating(3),
            WearCommand.StartRadio,
            WearCommand.SetGuestDj(GuestDJMode.ArtistMix.key),
            WearCommand.JumpToQueueIndex(7),
            WearCommand.RequestSync,
        )
        for (command in commands) {
            val encoded = WearCodec.encodeCommand(command)
            assertEquals(command, WearCodec.decodeCommand(encoded))
        }

        assertEquals(
            WearCommand.SetRating(5),
            WearCodec.decodeCommand("""{"version":1,"type":"set_rating","stars":99}"""),
        )
        assertEquals(
            WearCommand.SetRating(0),
            WearCodec.decodeCommand("""{"version":1,"type":"set_rating","stars":-2}"""),
        )
        assertNull(WearCodec.decodeCommand("""{"version":1,"type":"set_rating"}"""))
        assertNull(WearCodec.decodeCommand("""{"version":1,"type":"set_guest_dj","modeKey":"bad_mode"}"""))
        assertNull(WearCodec.decodeCommand("""{"version":1,"type":"jump_to_queue_index","index":-1}"""))
        assertNull(WearCodec.decodeCommand("""{"version":1,"type":"unknown_cmd"}"""))
        assertNull(WearCodec.decodeCommand("x".repeat(WearCodec.MAX_COMMAND_CHARS + 1)))
    }

    @Test fun wearTransportPublishesAndDispatchesCommands() {
        val published = mutableListOf<String>()
        var registered: WearCommandListener? = null
        val transport = object : WearTransport {
            override fun publishSnapshot(json: String) {
                published += json
            }

            override fun setCommandListener(listener: WearCommandListener?) {
                registered = listener
            }
        }
        val received = mutableListOf<WearCommand>()
        transport.setCommandListener { json ->
            WearCodec.decodeCommand(json)?.let(received::add)
        }
        val snapshotJson = WearCodec.encodeSnapshot(WearPlaybackSnapshot(trackId = "t1", title = "Track"))
        transport.publishSnapshot(snapshotJson)
        registered?.onCommand(WearCodec.encodeCommand(WearCommand.PlayPause))

        assertEquals(listOf(snapshotJson), published)
        assertEquals(listOf(WearCommand.PlayPause), received)
    }
}
