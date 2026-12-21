package app.otohari.core

import kotlin.math.pow
import org.json.JSONObject

enum class StatusTone(val key: String) { Info("info"), Success("success"), Warning("warning"), Error("error") }
data class StatusColors(val background: Int, val foreground: Int)

/** sRGB values without alpha, in the same order as the device theme key. */
data class Palette(val canvas: Int, val surface: Int, val text: Int, val muted: Int, val accent: Int,
                   val raised: Int = surface, val onAccent: Int = canvas, val line: Int = muted,
                   val action: Int = accent, val onAction: Int = onAccent,
                   val heading: Int = accent, val edge: Int = line, val focus: Int? = null,
                   val actionEdge: Int? = null, val statuses: Map<StatusTone, StatusColors> = emptyMap()) {
    internal val values get() = listOf(canvas, surface, text, muted, accent)
    val dark get() = light(canvas) < light(text)
    internal val readable get() = listOf(canvas, surface).all { bg ->
        listOf(text, muted, accent).all { fg ->
            val a = light(bg) + .05
            val b = light(fg) + .05
            maxOf(a, b) >= 4.5 * minOf(a, b)
        }
    }
}

internal fun light(color: Int): Double {
    fun channel(shift: Int): Double {
        val v = ((color shr shift) and 255) / 255.0
        return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
    }
    return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
}

enum class ThemePreset(val colors: Palette?) {
    Dark(Palette(0x090e0b, 0x121913, 0xf3f5ef, 0xbac9b8, 0xb8ef64)),
    Light(Palette(0xf6f3e8, 0xfffdf5, 0x0e2e1d, 0x3f5649, 0x1e6a38)),
    Midnight(Palette(0x090e0b, 0x0b0f0c, 0xf3f5ef, 0xa9b8a8, 0xb8ef64)),
    System(null),
    Studio(Palette(0x131c20, 0x1b272c, 0xf3f6f1, 0xadbfbd, 0xb5ebc5)),
    Paper(Palette(0xf8f5ed, 0xfffdf6, 0x201e19, 0x615c51, 0x754020)),
    Ocean(Palette(0x0c1522, 0x142437, 0xecf7ff, 0xaabbcf, 0x8bdaf9)),
    Dusk(Palette(0x1c141f, 0x2a2030, 0xfff3f8, 0xc7b4c9, 0xffba9e));

    fun resolve(dark: Boolean) = colors ?: requireNotNull(if (dark) Dark.colors else Light.colors)
}

@ConsistentCopyVisibility
data class DeviceTheme private constructor(val preset: ThemePreset?, val profile: Palette?, val custom: ThemeDraft? = null) {
    constructor(preset: ThemePreset = ThemePreset.Dark) : this(preset, null)
    val title get() = preset?.name ?: custom?.name ?: "DN profile"
    val key get() = preset?.name?.lowercase() ?: custom?.json ?: requireNotNull(profile).values.joinToString("") { it.toString(16).padStart(6, '0') }
    fun resolve(dark: Boolean) = preset?.resolve(dark) ?: custom?.palette ?: requireNotNull(profile)

    // Keep the stored theme key and imported profile unchanged. A bright fill
    // and a readable standalone glyph have different contrast requirements.
    fun phonePalette(dark: Boolean): Palette {
        val colors = resolve(dark)
        val option = if (preset == ThemePreset.System) {
            if (dark) ThemePreset.Dark else ThemePreset.Light
        } else preset
        return when (option) {
            ThemePreset.Light -> Palette(0xf8f7f3, 0xfffefa, 0x1b1b19, 0x585854, 0x252523,
                raised = 0xeae9e4, onAccent = 0xfffefa, line = 0xd6d5cf, action = 0xb8ef64, onAction = 0x191917)
            ThemePreset.Dark, ThemePreset.Midnight -> colors.copy(
                raised = if (option == ThemePreset.Dark) 0x263128 else 0x2c3a2f,
                onAccent = 0x121a12, onAction = 0x121a12, line = 0x4d604d)
            null -> colors
            else -> ThemeDraft.from(this, dark).palette ?: colors
        }
    }

    companion object {
        internal fun custom(value: ThemeDraft) = DeviceTheme(null, null, value)
        private val roles = listOf("--color-base-100", "--color-base-200", "--color-base-content", "--dn-muted", "--color-primary")
        private fun withoutComments(css: String): String? {
            val clean = StringBuilder()
            var pos = 0
            while (true) {
                val open = css.indexOf("/*", pos)
                if (open < 0) return clean.append(css, pos, css.length).toString()
                clean.append(css, pos, open)
                val end = css.indexOf("*/", open + 2)
                if (end < 0) return null
                pos = end + 2
            }
        }

        private fun checked(values: List<Int>): DeviceTheme? {
            val colors = Palette(values[0], values[1], values[2], values[3], values[4])
            return if (colors.readable) DeviceTheme(null, colors) else null
        }

        fun restore(key: String?): DeviceTheme {
            if (key?.startsWith("{") == true) return ThemeDraft.read(key)?.applied() ?: DeviceTheme()
            ThemePreset.entries.find { it.name.lowercase() == key }?.let { return DeviceTheme(it) }
            if (key == null || key.length != 30 || !key.all { it in "0123456789abcdef" }) return DeviceTheme()
            return checked(key.chunked(6).map { it.toInt(16) }) ?: DeviceTheme()
        }

        // A one-time local copy. Only flat, top-level selectors and literal colors are supported.
        private fun allowsProfileColors(row: JSONObject): Boolean =
            !row.has("site") || row.optJSONObject("site")?.opt("allow_user_css") == true

        // Only an explicit reset can clear the last usable palette. A missing field,
        // unsupported theme or broken response must leave the offline copy alone.
        internal fun followed(row: JSONObject, dark: Boolean): DeviceTheme? {
            importProfile(row, dark)?.let { return it }
            if (row.opt("theme") === JSONObject.NULL && (row.opt("stored") == false ||
                row.optJSONObject("site")?.opt("allow_user_css") == false ||
                row.optJSONObject("custom_css")?.opt("enabled") == false)) return null
            throw IllegalArgumentException("Unsupported account theme")
        }

        internal fun importProfile(row: JSONObject, dark: Boolean): DeviceTheme? {
            val preset = when (row.opt("theme")) {
                "dark" -> ThemePreset.Dark
                "light" -> ThemePreset.Light
                "midnight" -> ThemePreset.Midnight
                "system" -> ThemePreset.System
                else -> null
            }
            // DN keeps the listener's sheet in the response even when the site disables it.
            if (!allowsProfileColors(row)) return preset?.let { DeviceTheme(it) }
            val custom = row.optJSONObject("custom_css")
            val css = if (custom?.opt("enabled") == true) custom.opt("text") as? String ?: return null else ""
            if (css.length > 65536) return null
            if (css.isBlank()) return preset?.let { DeviceTheme(it) }
            val base = when (preset) {
                ThemePreset.System -> if (dark) ThemePreset.Dark else ThemePreset.Light
                else -> preset ?: ThemePreset.Dark
            }
            val mode = base.name.lowercase()
            val values = base.resolve(dark).values.toMutableList()
            val ranks = IntArray(roles.size)
            val clean = withoutComments(css) ?: return null
            var start = 0
            var block = -1
            var rank = 0
            var depth = 0
            for ((index, c) in clean.withIndex()) {
                if (c == '{') {
                    depth++
                    if (depth > 1) { rank = 0; continue }
                    rank = clean.substring(start, index).split(',').maxOf { selector ->
                        when (selector.trim()) {
                            "html" -> 1
                            ":root", "[data-theme]", "[data-theme='$mode']", "[data-theme=\"$mode\"]", "[data-theme=$mode]" -> 10
                            else -> 0
                        }
                    }
                    block = index + 1
                } else if (c == '}') {
                    depth--
                    if (depth < 0) return null
                    if (depth != 0) continue
                    start = index + 1
                    if (rank == 0) continue
                    for (part in clean.substring(block, index).split(';')) {
                        val slot = roles.indexOf(part.substringBefore(':').trim())
                        if (slot < 0 || ranks[slot] > rank) continue
                        val value = ProfileColor.parse(part.substringAfter(':').trim()) ?: continue
                        values[slot] = value
                        ranks[slot] = rank
                    }
                }
            }
            return if (depth == 0 && ranks.any { it > 0 }) checked(values) else null
        }
    }
}

suspend fun DroppedNeedle.Session.profileTheme(dark: Boolean) = DeviceTheme.importProfile(read("me/appearance"), dark)
suspend fun DroppedNeedle.Session.followedTheme(dark: Boolean) = DeviceTheme.followed(read("me/appearance"), dark)
