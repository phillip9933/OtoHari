package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class ThemeDraftTest {
    private val sample = ThemeDraft.from(DeviceTheme(ThemePreset.Studio), true)
        .copy(name = "紙", roles = mapOf("--dn-focus" to "#ffAAbb"), typeface = "serif", spacing = 24, corners = 0)

    @Test fun presetsAndCustomThemesSurviveSharingAndListenerRestore() {
        for (preset in ThemePreset.entries) for (dark in listOf(true, false)) {
            val draft = ThemeDraft.from(DeviceTheme(preset), dark)
            assertNull(preset.name, draft.issue)
            assertEquals(draft, ThemeDraft.read(draft.json!!))
            assertEquals(draft, DeviceTheme.restore(draft.applied()!!.key).custom)
        }
        assertEquals(sample, ThemeDraft.read(sample.json!!))
        assertEquals(sample, DeviceTheme.restore(sample.applied()!!.key).custom)
    }

    @Test fun lowContrastCanBeEditedButNotActivated() {
        for (key in listOf("accent", "muted", "text", "on-accent")) {
            val bad = sample.copy(colors = sample.colors + (key to sample.colors.getValue(if (key == "on-accent") "accent" else "bg")))
            assertEquals(bad, ThemeDraft.read(bad.json!!))
            assertNotNull(bad.issue)
            assertNull(bad.applied())
            assertEquals(DeviceTheme(), DeviceTheme.restore(bad.json))
        }
    }

    @Test fun remoteChannelStepsPreserveNeighborsAndClamp() {
        val edited = sample.withChannel("accent", 0, 257).withChannel("accent", 16, -1)
        assertEquals("#00ebff", edited.colors["accent"])
        assertEquals("#b5ebc5", sample.colors["accent"])
        assertEquals(edited, edited.withChannel("accent", 7, 0))
    }

    @Test fun brokenThemeDoesNotReplaceDraft() {
        val json = sample.json!!
        for (value in listOf(json + "x", json.repeat(20), json.replace("--dn-focus","unknown"),
            json.replace("#ffAAbb","url(x)"), json.replace("serif","custom"), json.replace("紙"," "),
            json.replace("\"version\":1","\"version\":2"), json.replace("\"spacing\":24","\"spacing\":25"))) {
            assertNull(ThemeDraft.read(value))
        }
    }
}
