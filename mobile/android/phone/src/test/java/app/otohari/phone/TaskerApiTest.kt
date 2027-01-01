package app.otohari.phone

import app.otohari.core.GuestDJMode
import app.otohari.listening.TaskerBridge.Command
import app.otohari.listening.TaskerBridge.EventKind
import app.otohari.listening.TaskerBridge.PlaybackSnapshot
import app.otohari.listening.TaskerBridge.QueryKind
import org.junit.Assert.*
import org.junit.Test

class TaskerApiTest {
    @Test fun simpleTransportAndFeedbackActionsParseCleanly() {
        assertEquals(Command.PlayPause, TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_PAUSE))
        assertEquals(Command.Play, TaskerApi.parseCommand(TaskerApi.ACTION_PLAY))
        assertEquals(Command.Pause, TaskerApi.parseCommand(TaskerApi.ACTION_PAUSE))
        assertEquals(Command.Next, TaskerApi.parseCommand(TaskerApi.ACTION_NEXT))
        assertEquals(Command.Previous, TaskerApi.parseCommand(TaskerApi.ACTION_PREVIOUS))
        assertEquals(Command.Stop, TaskerApi.parseCommand(TaskerApi.ACTION_STOP))
        assertEquals(Command.StartRadio, TaskerApi.parseCommand(TaskerApi.ACTION_START_RADIO))
        assertEquals(Command.ToggleFavorite, TaskerApi.parseCommand(TaskerApi.ACTION_TOGGLE_FAVORITE))
    }

    @Test fun playQuerySupportsKindsAndDefaultsToTrack() {
        assertEquals(
            Command.PlayQuery("Midnight City", QueryKind.Track),
            TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "  Midnight City  ")),
        )
        assertEquals(
            Command.PlayQuery("Boards of Canada", QueryKind.Artist),
            TaskerApi.parseCommand(
                TaskerApi.ACTION_PLAY_QUERY,
                mapOf(TaskerApi.EXTRA_QUERY to "Boards of Canada", TaskerApi.EXTRA_KIND to "ARTIST"),
            ),
        )
        assertEquals(
            Command.PlayQuery("Geogaddi", QueryKind.Album),
            TaskerApi.parseCommand(
                TaskerApi.ACTION_PLAY_QUERY,
                mapOf(TaskerApi.EXTRA_QUERY to "Geogaddi", TaskerApi.EXTRA_KIND to "album"),
            ),
        )
        assertEquals(
            Command.PlayQuery("Late Night", QueryKind.Playlist),
            TaskerApi.parseCommand(
                TaskerApi.ACTION_PLAY_QUERY,
                mapOf(TaskerApi.EXTRA_QUERY to "Late Night", TaskerApi.EXTRA_KIND to "playlist"),
            ),
        )
        assertNull(
            TaskerApi.parseCommand(
                TaskerApi.ACTION_PLAY_QUERY,
                mapOf(TaskerApi.EXTRA_QUERY to "Late Night", TaskerApi.EXTRA_KIND to "podcast"),
            ),
        )
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, emptyMap()))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "   ")))
    }

    @Test fun musicEqAcceptsOnlyKnownPresetsAndExplicitOff() {
        fun parse(value: Any?) = TaskerApi.parseCommand(TaskerApi.ACTION_SET_MUSIC_EQ, mapOf(TaskerApi.EXTRA_PRESET to value))
        assertTrue(TaskerApi.ACTION_SET_MUSIC_EQ in TaskerApi.supportedActions)
        for (name in app.otohari.core.SoundSettings.presets.keys) assertEquals(Command.SetMusicEq(name), parse(" ${name.lowercase()} "))
        assertEquals(Command.SetMusicEq(null), parse("OFF"))
        listOf(null, "", false, 0, "custom", "Rock".padEnd(129), "file:///Rock").forEach { assertNull(parse(it)) }
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_MUSIC_EQ, mapOf("preset" to "Rock", "token" to "xxx")))
    }

    @Test fun guestDjRatingAndSleepTimerValidateAndClampExtras() {
        for (mode in GuestDJMode.entries) {
            assertEquals(
                Command.SetGuestDj(mode),
                TaskerApi.parseCommand(TaskerApi.ACTION_SET_GUEST_DJ, mapOf(TaskerApi.EXTRA_MODE to " ${mode.key.uppercase()} ")),
            )
        }
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_GUEST_DJ, mapOf(TaskerApi.EXTRA_MODE to "unknown")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_GUEST_DJ, emptyMap()))

        assertEquals(
            Command.SetRating(4),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, mapOf(TaskerApi.EXTRA_STARS to 4)),
        )
        assertEquals(
            Command.SetRating(3),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, mapOf(TaskerApi.EXTRA_STARS to " 3 ")),
        )
        assertEquals(
            Command.SetRating(0),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, mapOf(TaskerApi.EXTRA_STARS to -2)),
        )
        assertEquals(
            Command.SetRating(5),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, mapOf(TaskerApi.EXTRA_STARS to 99)),
        )
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, mapOf(TaskerApi.EXTRA_STARS to "five")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_RATING, emptyMap()))

        assertEquals(
            Command.SetSleepTimer(minutes = 30, endOfTrack = false),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_MINUTES to 30)),
        )
        assertEquals(
            Command.SetSleepTimer(minutes = 240, endOfTrack = false),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_MINUTES to "999")),
        )
        assertEquals(
            Command.SetSleepTimer(minutes = 0, endOfTrack = false),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_MINUTES to 0)),
        )
        assertEquals(
            Command.SetSleepTimer(minutes = null, endOfTrack = true),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_END_OF_TRACK to true)),
        )
        assertEquals(
            Command.SetSleepTimer(minutes = null, endOfTrack = true),
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_END_OF_TRACK to "true")),
        )
        assertNull(
            TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, mapOf(TaskerApi.EXTRA_END_OF_TRACK to "maybe")),
        )
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_SET_SLEEP_TIMER, emptyMap()))
    }

    @Test fun securitySanitizerRejectsUntrustedDataUrisCredentialsAndOversizedQueries() {
        assertNull(TaskerApi.parseCommand(intent = null))
        assertNull(TaskerApi.parseCommand(action = null))
        assertNull(TaskerApi.parseCommand("app.otohari.action.UNKNOWN"))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY, hasData = true))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY, hasClipData = true))

        for (forbiddenKey in listOf(
            "url", "URI", "file", "path", "server", "server_url", "base_url",
            "endpoint", "stream_url", "token", "access_token", "auth_token",
            "auth", "Authorization", "bearer", "password", "secret", "cookie",
            "header", "headers", "api_key", "apikey",
        )) {
            assertNull(
                "Forbidden key $forbiddenKey should be rejected",
                TaskerApi.parseCommand(TaskerApi.ACTION_PLAY, mapOf(forbiddenKey to "value")),
            )
        }

        val tooLong = "a".repeat(TaskerApi.MAX_QUERY_LENGTH + 1)
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to tooLong)))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "bad\nquery")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "https://evil.invalid/track")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "song ftp://evil.invalid/a")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "file:///etc/passwd")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "Bearer secret-jwt")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "token=abc123")))
        assertNull(TaskerApi.parseCommand(TaskerApi.ACTION_PLAY_QUERY, mapOf(TaskerApi.EXTRA_QUERY to "spotify:track:1234567890123456789012")))
    }

    @Test fun outboundEventPayloadContainsAllRequiredSanitizedExtras() {
        assertEquals(TaskerApi.EVENT_TRACK_CHANGED, TaskerApi.eventAction(EventKind.TrackChanged))
        assertEquals(TaskerApi.EVENT_PLAYBACK_STATE_CHANGED, TaskerApi.eventAction(EventKind.PlaybackStateChanged))

        val snapshot = PlaybackSnapshot(
            trackId = "id-" + "x".repeat(300),
            title = "Title " + "t".repeat(300),
            artist = "Artist",
            album = "Album",
            isPlaying = true,
            durationMs = -42L,
            isFavorite = true,
            rating = 9,
            guestDj = GuestDJMode.DeepCuts.key,
        )
        val extras = TaskerApi.eventExtras(snapshot)
        assertEquals(
            setOf(
                TaskerApi.EXTRA_TRACK_ID,
                TaskerApi.EXTRA_TITLE,
                TaskerApi.EXTRA_ARTIST,
                TaskerApi.EXTRA_ALBUM,
                TaskerApi.EXTRA_DURATION_MS,
                TaskerApi.EXTRA_IS_PLAYING,
                TaskerApi.EXTRA_IS_FAVORITE,
                TaskerApi.EXTRA_RATING,
                TaskerApi.EXTRA_GUEST_DJ,
            ),
            extras.keys,
        )
        assertEquals(TaskerApi.MAX_EVENT_STRING_LENGTH, (extras[TaskerApi.EXTRA_TRACK_ID] as String).length)
        assertEquals(TaskerApi.MAX_EVENT_STRING_LENGTH, (extras[TaskerApi.EXTRA_TITLE] as String).length)
        assertEquals("Artist", extras[TaskerApi.EXTRA_ARTIST])
        assertEquals("Album", extras[TaskerApi.EXTRA_ALBUM])
        assertEquals(0L, extras[TaskerApi.EXTRA_DURATION_MS])
        assertEquals(true, extras[TaskerApi.EXTRA_IS_PLAYING])
        assertEquals(true, extras[TaskerApi.EXTRA_IS_FAVORITE])
        assertEquals(5, extras[TaskerApi.EXTRA_RATING])
        assertEquals("deep_cuts", extras[TaskerApi.EXTRA_GUEST_DJ])
    }
}
