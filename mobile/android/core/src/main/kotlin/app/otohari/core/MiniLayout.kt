package app.otohari.core

import org.json.JSONObject

enum class MiniButton(val key: String, val title: String) {
    None("none", "None"), Previous("previous", "Previous"), Next("next", "Next"), Queue("queue", "Queue")
}

enum class MiniText(val key: String, val title: String) {
    Artist("artist", "Artist"), Album("album", "Album"), Both("artist-album", "Artist and album"), Hidden("hidden", "Hidden");

    fun display(artist: String, album: String) = when (this) {
        Artist -> artist
        Album -> album
        Both -> listOf(artist, album).filter(String::isNotBlank).joinToString(" · ")
        Hidden -> ""
    }
}

data class MiniLayout(val artwork: Boolean = true, val secondary: MiniText = MiniText.Artist,
                      val progress: Boolean = false, val before: MiniButton = MiniButton.None,
                      val after: MiniButton = MiniButton.Next) {
    init { require(before != after || before == MiniButton.None) }

    // Choosing a button already on the other side exchanges the two shortcuts.
    fun placing(left: Boolean, button: MiniButton) = when {
        button != MiniButton.None && button == (if (left) after else before) -> copy(before = after, after = before)
        left -> copy(before = button)
        else -> copy(after = button)
    }

    fun encode(): String = JSONObject().put("artwork", artwork).put("secondary", secondary.key)
        .put("progress", progress).put("before", before.key).put("after", after.key).toString()

    companion object {
        fun restore(raw: String?): MiniLayout {
            val row = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return MiniLayout()
            val before = MiniButton.entries.find { it.key == row.opt("before") } ?: MiniButton.None
            val after = MiniButton.entries.find { it.key == row.opt("after") } ?: MiniButton.Next
            return MiniLayout(row.opt("artwork") != false, MiniText.entries.find { it.key == row.opt("secondary") } ?: MiniText.Artist,
                row.opt("progress") == true, before, if (before == after) MiniButton.None else after)
        }
    }
}
