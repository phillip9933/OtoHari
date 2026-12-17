package app.otohari.core

import org.json.JSONObject

/** A read-only page for the earlier phone board. A tablet edits its own scaled draft. */
data class EarlierLayouts(val choices: List<LayoutChoice>, val skipped: Int, val next: Int?) {
    companion object {
        fun page(raw: String, target: LayoutTarget, offset: Int): EarlierLayouts {
            require(offset in 0..Int.MAX_VALUE - 4 && target != LayoutTarget.TV)
            val page = JSONObject(raw)
            val entries = page.getJSONArray("entries")
            val more = page.get("more") as Boolean
            require(entries.length() <= 4 && (!more || entries.length() == 4))
            val source = target.fallback ?: target
            val choices = (0 until entries.length()).mapNotNull { index ->
                val row = entries.optJSONObject(index) ?: return@mapNotNull null
                val active = row.opt("name") == JSONObject.NULL && offset + index == 0
                val name = if (active) "Current in 1.8" else row.opt("name") as? String ?: return@mapNotNull null
                if (name.isBlank() || name.length > 80 || name.any { it.isISOControl() }) return@mapNotNull null
                val grid = PlayerGrid.decode(row.opt("layout") as? String) ?: return@mapNotNull null
                LayoutChoice("earlier:" + (offset + index), name, source, grid, if (active) "1.8 player" else "1.8 preset")
            }
            return EarlierLayouts(choices, entries.length() - choices.size, if (more) offset + entries.length() else null)
        }
    }
}
