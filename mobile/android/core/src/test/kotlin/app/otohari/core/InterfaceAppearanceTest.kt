package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class InterfaceAppearanceTest {
    @Test fun restoreStylePreservesNavigationAndNormalizesInvalidFields() {
        val raw = """{"surface":"glass","blur":25,"bar":"floating","motion":"off","tabs":["artists","other","artists","library","albums","requests","settings","search"]}"""
        val style = InterfaceAppearance.restore(raw)
        assertEquals(PanelSurface.Glass, style.surface)
        assertEquals(PanelSurface.Blur, InterfaceAppearance.restore(raw, legacy = true).surface)
        assertEquals(24, style.blur)
        assertEquals(ScreenMotion.Off, style.motion)
        assertEquals(listOf("artists","library","albums","requests","settings"), style.tabs)
        assertEquals(style, InterfaceAppearance.restore(style.encode()))
        assertEquals(InterfaceAppearance(floating = true, tabs = style.tabs), style.resetStyle())
        assertEquals(InterfaceAppearance(), InterfaceAppearance.restore("""{"blur":true,"motion":false}"""))
        assertEquals(14, InterfaceAppearance.restore("""{"blur":2.5}""").blur)
        assertEquals(emptyList<String>(), InterfaceAppearance.restore("""{"tabs":[]}""").tabs)
    }
}
