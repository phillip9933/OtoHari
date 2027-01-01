package app.otohari.phone

import android.content.Context
import android.content.Intent
import app.otohari.core.GuestDJMode
import app.otohari.core.SoundSettings
import app.otohari.core.QuickMusic
import app.otohari.core.SongLink
import app.otohari.listening.TaskerBridge.Command
import app.otohari.listening.TaskerBridge.EventKind
import app.otohari.listening.TaskerBridge.PlaybackSnapshot
import app.otohari.listening.TaskerBridge.QueryKind

/**
 * Contract, opt-in preference gate, and strict input sanitizer for the OtoHari Tasker Broadcast API.
 */
object TaskerApi {
    const val PREF_FILE = "tasker-api"
    const val PREF_ENABLED = "enabled"

    const val ACTION_PLAY_PAUSE = "app.otohari.action.PLAY_PAUSE"
    const val ACTION_PLAY = "app.otohari.action.PLAY"
    const val ACTION_PAUSE = "app.otohari.action.PAUSE"
    const val ACTION_NEXT = "app.otohari.action.NEXT"
    const val ACTION_PREVIOUS = "app.otohari.action.PREVIOUS"
    const val ACTION_STOP = "app.otohari.action.STOP"
    const val ACTION_PLAY_QUERY = "app.otohari.action.PLAY_QUERY"
    const val ACTION_START_RADIO = "app.otohari.action.START_RADIO"
    const val ACTION_SET_MUSIC_EQ = "app.otohari.action.SET_MUSIC_EQ"
    const val ACTION_SET_GUEST_DJ = "app.otohari.action.SET_GUEST_DJ"
    const val ACTION_TOGGLE_FAVORITE = "app.otohari.action.TOGGLE_FAVORITE"
    const val ACTION_SET_RATING = "app.otohari.action.SET_RATING"
    const val ACTION_SET_SLEEP_TIMER = "app.otohari.action.SET_SLEEP_TIMER"

    const val EVENT_TRACK_CHANGED = "app.otohari.event.TRACK_CHANGED"
    const val EVENT_PLAYBACK_STATE_CHANGED = "app.otohari.event.PLAYBACK_STATE_CHANGED"

    const val EXTRA_QUERY = "query"
    const val EXTRA_KIND = "kind"
    const val EXTRA_PRESET = "preset"
    const val EXTRA_MODE = "mode"
    const val EXTRA_STARS = "stars"
    const val EXTRA_MINUTES = "minutes"
    const val EXTRA_END_OF_TRACK = "end_of_track"

    const val EXTRA_TRACK_ID = "track_id"
    const val EXTRA_TITLE = "title"
    const val EXTRA_ARTIST = "artist"
    const val EXTRA_ALBUM = "album"
    const val EXTRA_DURATION_MS = "duration_ms"
    const val EXTRA_IS_PLAYING = "is_playing"
    const val EXTRA_IS_FAVORITE = "is_favorite"
    const val EXTRA_RATING = "rating"
    const val EXTRA_GUEST_DJ = "guest_dj"

    const val MAX_QUERY_LENGTH = 128
    const val MAX_SLEEP_MINUTES = 240
    const val MAX_EVENT_STRING_LENGTH = 256

    val supportedActions: Set<String> = setOf(
        ACTION_PLAY_PAUSE,
        ACTION_PLAY,
        ACTION_PAUSE,
        ACTION_NEXT,
        ACTION_PREVIOUS,
        ACTION_STOP,
        ACTION_PLAY_QUERY,
        ACTION_START_RADIO,
        ACTION_SET_MUSIC_EQ,
        ACTION_SET_GUEST_DJ,
        ACTION_TOGGLE_FAVORITE,
        ACTION_SET_RATING,
        ACTION_SET_SLEEP_TIMER,
    )

    private val forbiddenExtraKeys: Set<String> = setOf(
        "url",
        "uri",
        "file",
        "path",
        "server",
        "server_url",
        "base_url",
        "endpoint",
        "stream_url",
        "token",
        "access_token",
        "auth_token",
        "auth",
        "authorization",
        "bearer",
        "password",
        "secret",
        "cookie",
        "header",
        "headers",
        "api_key",
        "apikey",
    )

    private val uriSchemePattern = Regex("[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val credentialFragmentPattern = Regex("(?i)\\b(bearer\\s+|token=|authorization:|https?://|file://|content://|otohari://)")

    fun isEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getBoolean(PREF_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_ENABLED, enabled)
            .apply()
    }

    /**
     * Parses and sanitizes an incoming broadcast [Intent]. Returns null when the action is unknown,
     * data/clipData is attached, forbidden credential/URL extras are present, or required extras fail validation.
     */
    fun parseCommand(intent: Intent?): Command? {
        if (intent == null) return null
        val action = intent.action ?: return null
        val hasData = intent.data != null
        val hasClipData = intent.clipData != null
        val extrasMap = extractExtras(intent) ?: return null
        return parseCommand(action, extrasMap, hasData = hasData, hasClipData = hasClipData)
    }

    @Suppress("DEPRECATION")
    private fun extractExtras(intent: Intent): Map<String, Any?>? = runCatching {
        val bundle = intent.extras ?: return@runCatching emptyMap()
        bundle.keySet().associateWith { key -> bundle.get(key) }
    }.getOrNull()

    internal fun parseCommand(
        action: String?,
        extras: Map<String, Any?> = emptyMap(),
        hasData: Boolean = false,
        hasClipData: Boolean = false,
    ): Command? {
        if (action == null || action !in supportedActions) return null
        if (hasData || hasClipData) return null

        for (key in extras.keys) {
            if (key.lowercase() in forbiddenExtraKeys) return null
        }

        return when (action) {
            ACTION_PLAY_PAUSE -> Command.PlayPause
            ACTION_PLAY -> Command.Play
            ACTION_PAUSE -> Command.Pause
            ACTION_NEXT -> Command.Next
            ACTION_PREVIOUS -> Command.Previous
            ACTION_STOP -> Command.Stop
            ACTION_START_RADIO -> Command.StartRadio
            ACTION_TOGGLE_FAVORITE -> Command.ToggleFavorite
            ACTION_PLAY_QUERY -> {
                val query = sanitizeQuery(extras[EXTRA_QUERY]) ?: return null
                val kind = parseQueryKind(extras[EXTRA_KIND]) ?: return null
                Command.PlayQuery(query, kind)
            }
            ACTION_SET_MUSIC_EQ -> {
                val preset = (extras[EXTRA_PRESET] as? String)?.takeIf { it.length <= 32 }?.trim() ?: return null
                if (preset.equals("off", ignoreCase = true)) Command.SetMusicEq(null)
                else Command.SetMusicEq(SoundSettings.presets.keys.firstOrNull { it.equals(preset, ignoreCase = true) } ?: return null)
            }
            ACTION_SET_GUEST_DJ -> {
                val rawMode = (extras[EXTRA_MODE] as? String)?.trim()?.lowercase() ?: return null
                val mode = GuestDJMode.entries.firstOrNull { it.key == rawMode } ?: return null
                Command.SetGuestDj(mode)
            }
            ACTION_SET_RATING -> {
                val stars = readIntExtra(extras[EXTRA_STARS]) ?: return null
                Command.SetRating(stars.coerceIn(0, 5))
            }
            ACTION_SET_SLEEP_TIMER -> parseSleepTimer(extras[EXTRA_MINUTES], extras[EXTRA_END_OF_TRACK])
            else -> null
        }
    }

    internal fun eventAction(event: EventKind): String = when (event) {
        EventKind.TrackChanged -> EVENT_TRACK_CHANGED
        EventKind.PlaybackStateChanged -> EVENT_PLAYBACK_STATE_CHANGED
    }

    internal fun eventExtras(snapshot: PlaybackSnapshot): Map<String, Any> = mapOf(
        EXTRA_TRACK_ID to snapshot.trackId.take(MAX_EVENT_STRING_LENGTH),
        EXTRA_TITLE to snapshot.title.take(MAX_EVENT_STRING_LENGTH),
        EXTRA_ARTIST to snapshot.artist.take(MAX_EVENT_STRING_LENGTH),
        EXTRA_ALBUM to snapshot.album.take(MAX_EVENT_STRING_LENGTH),
        EXTRA_DURATION_MS to snapshot.durationMs.coerceAtLeast(0L),
        EXTRA_IS_PLAYING to snapshot.isPlaying,
        EXTRA_IS_FAVORITE to snapshot.isFavorite,
        EXTRA_RATING to snapshot.rating.coerceIn(0, 5),
        EXTRA_GUEST_DJ to snapshot.guestDj.take(MAX_EVENT_STRING_LENGTH),
    )

    fun eventIntent(context: Context, event: EventKind, snapshot: PlaybackSnapshot): Intent =
        Intent(eventAction(event)).apply {
            val payload = eventExtras(snapshot)
            putExtra(EXTRA_TRACK_ID, payload[EXTRA_TRACK_ID] as String)
            putExtra(EXTRA_TITLE, payload[EXTRA_TITLE] as String)
            putExtra(EXTRA_ARTIST, payload[EXTRA_ARTIST] as String)
            putExtra(EXTRA_ALBUM, payload[EXTRA_ALBUM] as String)
            putExtra(EXTRA_DURATION_MS, payload[EXTRA_DURATION_MS] as Long)
            putExtra(EXTRA_IS_PLAYING, payload[EXTRA_IS_PLAYING] as Boolean)
            putExtra(EXTRA_IS_FAVORITE, payload[EXTRA_IS_FAVORITE] as Boolean)
            putExtra(EXTRA_RATING, payload[EXTRA_RATING] as Int)
            putExtra(EXTRA_GUEST_DJ, payload[EXTRA_GUEST_DJ] as String)
        }

    internal fun sanitizeQuery(raw: Any?): String? {
        val text = (raw as? String)?.trim() ?: return null
        if (text.isEmpty() || text.length > MAX_QUERY_LENGTH) return null
        if (text.any { it.isISOControl() }) return null
        if (uriSchemePattern.containsMatchIn(text) || credentialFragmentPattern.containsMatchIn(text)) return null
        if (SongLink.present(text)) return null
        return QuickMusic.searchTerm(text)
    }

    private fun parseQueryKind(raw: Any?): QueryKind? {
        if (raw == null) return QueryKind.Track
        val text = (raw as? String)?.trim()?.lowercase() ?: return null
        if (text.isEmpty()) return QueryKind.Track
        return when (text) {
            "artist" -> QueryKind.Artist
            "album" -> QueryKind.Album
            "playlist" -> QueryKind.Playlist
            "track" -> QueryKind.Track
            else -> null
        }
    }

    private fun parseSleepTimer(rawMinutes: Any?, rawEndOfTrack: Any?): Command.SetSleepTimer? {
        val endOfTrack = if (rawEndOfTrack == null) false else readBooleanExtra(rawEndOfTrack) ?: return null
        if (endOfTrack) return Command.SetSleepTimer(minutes = null, endOfTrack = true)
        val minutes = readIntExtra(rawMinutes) ?: return null
        return Command.SetSleepTimer(minutes = minutes.coerceIn(0, MAX_SLEEP_MINUTES), endOfTrack = false)
    }

    private fun readIntExtra(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        is Short -> raw.toInt()
        is Byte -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }

    private fun readBooleanExtra(raw: Any?): Boolean? = when (raw) {
        is Boolean -> raw
        is String -> when (raw.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
        else -> null
    }
}
