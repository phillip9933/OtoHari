package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class ThemeDraftTest {
    @Test fun importedRolesAreAppliedWithoutChangingBrokenContrastInTheFile() {
        val roles = buildMap {
            put("--dn-title", "#fff0aa")
            put("--dn-action", "#111111")
            put("--dn-action-content", "#111111")
            put("--dn-edge", "#6789ab")
            put("--dn-action-edge", "#abc123")
            put("--dn-focus", "#998877")
            for (tone in StatusTone.entries) {
                put("--color-" + tone.key, "#ffffff")
                put("--color-" + tone.key + "-content", "#ffffff")
            }
        }
        val draft = sample.copy(roles = roles)
        val p = DeviceTheme.restore(draft.applied()!!.key).custom!!.palette!!
        assertEquals(0xfff0aa, p.heading)
        assertEquals(0x111111, p.action)
        assertEquals(0xffffff, p.onAction)
        assertEquals(0x6789ab, p.edge)
        assertEquals(0xabc123, p.actionEdge)
        assertEquals(0x998877, p.focus)
        for (tone in StatusTone.entries) assertEquals(StatusColors(0xffffff, 0), p.statuses[tone])
        assertEquals(roles, ThemeDraft.read(draft.json!!)!!.roles)
        val partial = sample.copy(roles = mapOf("--dn-title" to sample.colors.getValue("bg"))).palette!!
        assertEquals(partial.accent, partial.heading)
        assertEquals(partial.line, partial.edge)
        assertTrue(partial.statuses.isEmpty())
    }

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
