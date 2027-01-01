package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

@ConsistentCopyVisibility
data class ThemeCopy internal constructor(val id: String, val name: String, val credit: String, val theme: DeviceTheme) {
    companion object {
        fun local(theme: DeviceTheme): ThemeCopy? {
            val draft = theme.custom ?: return null
            return ThemeCopy("local:" + java.util.UUID.randomUUID(), draft.name, "Saved on this device", draft.applied() ?: return null)
        }
    }
}

/** Store a verified theme independently from the active selection and the listener's editable custom slot. */
class ThemeShelf private constructor(val copies: List<ThemeCopy>) {
    fun adding(copy: ThemeCopy): String? {
        if (copies.any { it.id == copy.id }) return null
        return encode(copies + copy)
    }

    fun removing(id: String): String? = encode(copies.filterNot { it.id == id })

    private fun encode(items: List<ThemeCopy>): String? {
        if (items.size > 100) return null
        return JSONArray(items.map {
            JSONObject().put("id", it.id).put("name", it.name).put("credit", it.credit).put("theme", it.theme.key)
        }).toString().takeIf { it.toByteArray().size <= limit }
    }

    companion object {
        private const val limit = 256 * 1024
        fun read(raw: String?): ThemeShelf? = runCatching {
            if (raw == null) return ThemeShelf(emptyList())
            require(raw.toByteArray().size <= limit)
            val rows = JSONArray(raw)
            require(rows.length() <= 100)
            val ids = mutableSetOf<String>()
            ThemeShelf(List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val id = row.get("id") as String
                val name = row.get("name") as String
                val credit = row.get("credit") as String
                require(ids.add(id) && id.length in 1..140 && name.length in 1..100 && credit.length in 1..160)
                ThemeCopy(id, name, credit, requireNotNull(ThemeDraft.read(row.get("theme") as String)?.applied()))
            })
        }.getOrNull()
    }
}
