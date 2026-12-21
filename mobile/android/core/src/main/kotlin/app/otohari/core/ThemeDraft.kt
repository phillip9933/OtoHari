package app.otohari.core

import org.json.JSONObject
import org.json.JSONTokener

/** OtoHari theme v1. A valid interchange file may still need contrast edits before use. */
data class ThemeDraft(
    val name: String, val colors: Map<String, String>, val corners: Int = 12,
    val spacing: Int = 16, val typeface: String = "sans", val base: String? = null,
    val roles: Map<String, String> = emptyMap()
) {
    fun color(key: String): Int? = colors[key]?.takeIf(hex::matches)?.drop(1)?.toInt(16)

    fun withChannel(key: String, shift: Int, level: Int): ThemeDraft {
        val current = color(key) ?: return this
        if (shift != 16 && shift != 8 && shift != 0) return this
        val updated = (current and (255 shl shift).inv()) or (level.coerceIn(0, 255) shl shift)
        return copy(colors = colors + (key to ("#" + updated.toString(16).padStart(6, '0'))))
    }

    private val valid get() = name.isNotBlank() && name.length <= 40 && name.none(Char::isISOControl) &&
        corners in 0..24 && spacing in 8..24 && typeface in fonts &&
        (base == null || base in listOf("dark", "light", "midnight")) &&
        colors.keys == labels.keys && colors.values.all(hex::matches) &&
        roles.all { it.key in roleKeys && hex.matches(it.value) }

    val json: String? get() {
        if (!valid) return null
        return JSONObject().put("version", 1).put("name", name.trim()).put("colors", JSONObject(colors))
            .put("corners", corners).put("spacing", spacing).put("typeface", typeface)
            .put("base", base).put("roles", if (roles.isEmpty()) null else JSONObject(roles))
            .toString().takeIf { it.length <= LIMIT }
    }

    val palette: Palette? get() {
        if (!valid) return null
        val bg = color("bg")!!
        val surface = color("surface")!!
        val accent = color("accent")!!
        val ink = color("on-accent")!!
        val line = color("line")!!
        fun role(key: String) = roles[key]?.drop(1)?.toInt(16)
        // A partial role override must never turn the label into the fill color.
        // Preserve the exact import and repair contrast only for display.
        fun foreground(fill: Int, requested: Int): Int = when {
            contrasts(fill, requested) -> requested
            contrasts(fill, 0) -> 0
            else -> 0xffffff
        }
        val fill = role("--dn-action") ?: accent
        val title = role("--dn-title")?.takeIf { contrasts(bg, it) && contrasts(surface, it) }
        val statuses = buildMap {
            for (tone in StatusTone.entries) {
                val key = "--color-" + tone.key
                if (key !in roles && "$key-content" !in roles) continue
                val back = role(key) ?: surface
                put(tone, StatusColors(back, foreground(back, role("$key-content") ?: color("text")!!)))
            }
        }
        return Palette(bg, surface, color("text")!!, color("muted")!!, accent, color("raised")!!, ink, line,
            action = fill, onAction = foreground(fill, role("--dn-action-content") ?: ink),
            heading = title ?: accent, edge = role("--dn-edge") ?: line, focus = role("--dn-focus"),
            actionEdge = role("--dn-action-edge"), statuses = statuses)
    }

    val issue: String? get() {
        if (name.isBlank() || name.length > 40 || name.any(Char::isISOControl)) return "Use a name of 1–40 characters."
        val missing = labels.keys.firstOrNull { color(it) == null }
        if (missing != null) return "Enter six hex digits for " + labels[missing] + "."
        val p = palette ?: return "Check the theme settings."
        for (field in listOf("text", "muted", "accent")) {
            val value = color(field)!!
            if (!contrasts(p.canvas, value) || !contrasts(p.surface, value))
                return "Increase contrast for " + labels[field] + " against Background and Surface."
        }
        if (!contrasts(p.onAccent, p.accent)) return "Increase contrast between Accent and On accent."
        return null
    }

    fun applied(): DeviceTheme? = if (issue == null) DeviceTheme.custom(copy(name = name.trim())) else null

    companion object {
        const val LIMIT = 4096
        val labels = linkedMapOf("bg" to "Background", "surface" to "Surface", "raised" to "Raised",
            "text" to "Text", "muted" to "Secondary text", "accent" to "Accent",
            "on-accent" to "On accent", "line" to "Dividers")
        val fonts = listOf("sans", "serif", "system")
        private val roleKeys = setOf("--dn-title", "--dn-action", "--dn-action-content", "--dn-action-edge",
            "--dn-focus", "--dn-edge", "--color-info", "--color-info-content", "--color-success",
            "--color-success-content", "--color-warning", "--color-warning-content", "--color-error", "--color-error-content")
        private val hex = Regex("#[0-9a-fA-F]{6}")
        private fun contrasts(a: Int, b: Int): Boolean {
            val x = light(a) + .05
            val y = light(b) + .05
            return maxOf(x, y) >= 4.5 * minOf(x, y)
        }

        fun from(theme: DeviceTheme, dark: Boolean, phone: Boolean = false): ThemeDraft {
            theme.custom?.let { return it }
            val p = if (phone) theme.phonePalette(dark) else theme.resolve(dark)
            val preset = if (theme.preset == ThemePreset.System) {
                if (dark) ThemePreset.Dark else ThemePreset.Light
            } else theme.preset
            val extras = when (preset) {
                ThemePreset.Studio -> listOf(0x26373e, 0x11251b, 0x52645f)
                ThemePreset.Paper -> listOf(0xeee9dc, 0xfffaee, 0xa89d89)
                ThemePreset.Ocean -> listOf(0x1e344b, 0x092333, 0x657f95)
                ThemePreset.Dusk -> listOf(0x392b42, 0x341d24, 0x8a728d)
                else -> listOf(p.raised, p.onAccent, p.line)
            }
            val values = listOf(p.canvas, p.surface, extras[0], p.text, p.muted, p.accent, extras[1], extras[2])
            val base = when (preset) {
                ThemePreset.Light -> "light"
                ThemePreset.Dark -> "dark"
                ThemePreset.Ocean, ThemePreset.Dusk, ThemePreset.Midnight -> "midnight"
                else -> null
            }
            return ThemeDraft(preset?.name ?: theme.title,
                labels.keys.zip(values.map { "#" + it.toString(16).padStart(6, '0') }).toMap(),
                if (preset == ThemePreset.Paper) 6 else 12, base = base)
        }

        fun read(raw: String): ThemeDraft? = runCatching {
            require(raw.length <= LIMIT && raw.count { it == '{' || it == '[' } <= 48)
            val parser = JSONTokener(raw)
            val obj = parser.nextValue() as JSONObject
            require(parser.nextClean().code == 0 && obj.get("version") == 1)
            fun values(key: String) = obj.getJSONObject(key).let { fields ->
                fields.keys().asSequence().associateWith { fields.get(it) as String }
            }
            val draft = ThemeDraft(obj.get("name") as String, values("colors"), obj.get("corners") as Int,
                obj.get("spacing") as Int, obj.get("typeface") as String,
                if (obj.has("base")) obj.get("base") as String else null,
                if (obj.has("roles")) values("roles") else emptyMap())
            require(draft.valid)
            draft.copy(name = draft.name.trim())
        }.getOrNull()
    }
}
