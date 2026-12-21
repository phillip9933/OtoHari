package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceThemeTest {
    @Test fun phoneColorsFollowSystemAndKeepImportedThemesIntact() {
        val light = DeviceTheme(ThemePreset.Light).phonePalette(true)
        assertEquals(light, DeviceTheme(ThemePreset.System).phonePalette(false))
        assertEquals(0xb8ef64, light.action)
        assertEquals(0x191917, light.onAction)
        assertEquals(0x252523, light.accent)
        assertNotEquals(light, ThemePreset.Light.resolve(false))
        assertTrue(DeviceTheme(ThemePreset.System).phonePalette(true).dark)
        for (preset in ThemePreset.entries) {
            val p = DeviceTheme(preset).phonePalette(false)
            assertTrue(p.readable)
            val a = app.otohari.core.light(p.action) + .05
            val b = app.otohari.core.light(p.onAction) + .05
            assertTrue(maxOf(a, b) >= 4.5 * minOf(a, b))
        }
        val custom = requireNotNull(ThemeDraft.from(DeviceTheme(ThemePreset.Light), false, phone = true).applied())
        assertEquals(light.canvas, custom.resolve(false).canvas)
        assertEquals(custom.resolve(false), custom.phonePalette(false))
    }

    @Test fun accountColorsRespectSitePolicyAndOnlyClearOnExplicitReset() {
        val row = JSONObject("""{"theme":"dark","site":{"allow_user_css":true},
            "custom_css":{"enabled":true,"text":":root{--color-primary:#ace}"}}""")
        assertEquals(0xaaccee, DeviceTheme.followed(row, true)?.profile?.accent)
        row.getJSONObject("site").put("allow_user_css", false)
        assertEquals(DeviceTheme(ThemePreset.Dark), DeviceTheme.importProfile(row, true))
        assertEquals(DeviceTheme(ThemePreset.Dark), DeviceTheme.followed(row, true))
        assertNull(DeviceTheme.followed(row.put("theme", JSONObject.NULL), true))
        assertNull(DeviceTheme.followed(JSONObject("""{"theme":null,"stored":false}"""), true))
        for (body in listOf("{}", """{"theme":"missing"}""", """{"theme":null,"site":{}}""")) {
            assertTrue(runCatching { DeviceTheme.followed(JSONObject(body), false) }.isFailure)
        }
    }

    private fun copy(css: String) = DeviceTheme.importProfile(JSONObject().put("theme","system")
        .put("custom_css", JSONObject().put("enabled", true).put("text", css)), true)

    @Test fun presetsHaveContrastAndFollowSystemChanges() {
        for (preset in ThemePreset.entries) {
            assertEquals(DeviceTheme(preset), DeviceTheme.restore(DeviceTheme(preset).key))
            for (dark in listOf(true, false)) assertTrue(preset.resolve(dark).readable)
        }
        assertTrue(ThemePreset.System.resolve(true).dark)
        assertFalse(ThemePreset.System.resolve(false).dark)
        assertEquals(DeviceTheme(), DeviceTheme.restore("f".repeat(30)))
        assertEquals(DeviceTheme(), DeviceTheme.restore("unknown"))
    }

    @Test fun copyOnlySupportedColorsAndKeepNoAccountData() {
        val value = copy("/* :root{--color-primary:#000} */ [data-theme='dark']{--color-primary:#abc} " +
            "html{--color-primary:#ddd} [data-theme=light]{--color-primary:#111} .ad{--color-primary:#000}")!!
        assertEquals("090e0b121913f3f5efbac9b8aabbcc", value.key)
        assertEquals(value, DeviceTheme.restore(value.key))
        for (invalid in listOf("#111", "url(https://example.test)", "var(--secret)", "#abcd", "#00000000", "#123456;", "#abc/*"))
            assertNull(copy(":root{--color-primary:$invalid}"))
        assertNull(copy("@media screen { :root {--color-primary:#eee} }"))
        assertNull(copy(":root{--color-base-200:#fff}"))
        assertNull(copy(":root{--color-primary:#fff}" + " ".repeat(65536)))
    }
}
