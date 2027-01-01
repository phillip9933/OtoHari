package app.otohari.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only send a canonical recording identifier to DN. Never fetch the shared URL. */
object SongLink {
    private val marker = Regex("""(?:^|\s)(?:https?://|spotify:track:)""", RegexOption.IGNORE_CASE)
    private val spotify = Regex("[a-zA-Z0-9]{22}")
    private val store = Regex("[0-9]{1,19}")
    private val video = Regex("[a-zA-Z0-9_-]{11}")
    fun present(input: String) = marker.containsMatchIn(input)
    fun extract(input: String): String? {
        if (input.length > 8192) return null
        return input.splitToSequence(Regex("""\s+""")).firstNotNullOfOrNull(::parse)
    }

    private fun parse(word: String): String? {
        if (word.startsWith("spotify:track:")) return word.takeIf { it.drop(14).matches(spotify) }
        if (!word.startsWith("https://", true) || word.any { it == '\\' || it.isISOControl() }) return null
        val url = word.toHttpUrlOrNull() ?: return null
        val authority = word.drop(8).substringBefore('/')
        if (!authority.equals(url.host, true) && !authority.equals(url.host + ":443", true)) return null
        val path = url.encodedPath.split('/').filter { it.isNotEmpty() }
        val id = path.lastOrNull() ?: return null
        return when (url.host) {
            "spotify.link" -> if (id.matches(Regex("[a-zA-Z0-9]{1,40}")) &&
                word.drop(8 + authority.length).substringBefore('?').substringBefore('#') == "/$id")
                "https://spotify.link/$id" else null
            "open.spotify.com" -> if (id.matches(spotify) && (path.size == 2 || path.size == 3 &&
                path.first().startsWith("intl-")) && path[path.size - 2] == "track") "https://open.spotify.com/track/$id" else null
            "deezer.com", "www.deezer.com" -> if (path.size in 2..3 && path[path.size - 2] == "track" &&
                id.matches(store)) "https://www.deezer.com/track/$id" else null
            "link.deezer.com" -> if (path.size == 2 && path.first() == "s" && id.matches(Regex("[a-zA-Z0-9]{1,40}")))
                "https://link.deezer.com/s/$id" else null
            "music.apple.com", "geo.music.apple.com" -> {
                val country = path.first().lowercase()
                if (!country.matches(Regex("[a-z]{2}"))) return null
                val song = when (path.getOrNull(1)) {
                    "album" -> url.queryParameter("i")
                    "song" -> id
                    else -> null
                }
                if (song != null && song.matches(store)) "https://music.apple.com/$country/song/$song" else null
            }
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be" -> {
                val code = when {
                    url.host == "youtu.be" -> id.takeIf { path.size == 1 }
                    path == listOf("watch") -> url.queryParameter("v")
                    url.host != "music.youtube.com" && path.size == 2 && path.first() == "shorts" -> id
                    else -> null
                }
                if (code != null && code.matches(video)) "https://youtu.be/$code" else null
            }
            "song.link" -> if (path.size == 2 && when (path.first()) {
                "s" -> id.matches(spotify)
                "d", "i" -> id.matches(store)
                else -> false
            }) "https://song.link/${path.first()}/$id" else null
            else -> null
        }
    }

    fun notice(status: String) = when (status) {
        "read" -> null
        "needs_spotify" -> "Your DN administrator needs to enable Spotify for this link."
        "no_match" -> "No matching recording. Try searching by title and artist."
        "unreadable" -> "DN couldn’t read this song link."
        else -> "This server didn’t resolve the link. Try searching by title and artist."
    }
}
