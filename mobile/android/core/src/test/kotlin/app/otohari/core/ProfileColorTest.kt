package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileColorTest {
    @Test fun opaqueColorsResolveToSrgb() {
        val colors = mapOf(
            "#aCf" to 0xaaccff,
            "#acfF" to 0xaaccff,
            "#AaCCFF" to 0xaaccff,
            "#AaCCffFF" to 0xaaccff,
            "RGB(255, 0, 128)" to 0xff0080,
            "rgba(100%,50%,0%,1.0)" to 0xff8000,
            "rgb(100% 127.5 0% / 100%)" to 0xff8000,
            "hsl(-120deg 100% 50%)" to 0x0000ff,
            "hsl(.5turn 100% 50%)" to 0x00ffff,
            "hsla(200grad, 100%, 50%, 1)" to 0x00ffff,
            "hsl(3.141592653589793rad 100% 50%)" to 0x00ffff,
            "hsl(390 100% 50% / 1.0)" to 0xff8000,
            "hsla(0 0% 80% / 100%)" to 0xcccccc,
        )
        for ((text, value) in colors) assertEquals(text, value, ProfileColor.parse(text))
    }

    @Test fun rejectTransparentOrUnsupportedColors() {
        val invalid = listOf(
            "#abc0",
            "#abce",
            "#abcdefee",
            "#abcdef00",
            "#abcff",
            "#xyz",
            "rgba(0,255,0,0.999999999999999999)",
            "rgb(100% 0% 0%/50%)",
            "rgb(1, 2%, 3)",
            "rgb(1,2,3 / 1)",
            "rgb(0 1 2 1)",
            "rgb(0 1 2/)",
            "rgb(0 0 0 / 1/1)",
            "rgb(256 0 0)",
            "rgb(1 2 NaN)",
            "rgb(1 2 3) red",
            "hsl(1, 2, 3)",
            "hsl(1 120% 0%)",
            "hsla(0, 50%, 60%,)",
            "hsl(30foo 80% 50%)",
            "var(--accent)",
            "rgb(calc(255) 1 2)",
            "url(https://example.test)",
            "rgb(" + "0".repeat(128) + " 0 0)",
        )
        for (text in invalid) assertNull(text, ProfileColor.parse(text))
    }

    @Test fun importStillRespectsPrecedenceContrastAndSitePolicy() {
        val css = ":root{--color-primary:rgb(255 204 170 / 100%);--dn-muted:hsl(0 0% 80%);--color-primary:#fff0}html{--color-primary:#fff}"
        val custom = JSONObject().put("enabled", true).put("text", css)
        val row = JSONObject().put("theme", "system").put("custom_css", custom)
        val theme = requireNotNull(DeviceTheme.importProfile(row, true))
        assertEquals("090e0b121913f3f5efccccccffccaa", theme.key)
        assertEquals(theme, DeviceTheme.restore(theme.key))
        custom.put("text", ":root{--color-primary:hsl(0 0% 5%)}")
        assertNull(DeviceTheme.importProfile(row, true))
        assertTrue(runCatching { DeviceTheme.followed(row, true) }.isFailure)
        row.put("site", JSONObject().put("allow_user_css", false))
        assertEquals(DeviceTheme(ThemePreset.System), DeviceTheme.importProfile(row, true))
    }
}
