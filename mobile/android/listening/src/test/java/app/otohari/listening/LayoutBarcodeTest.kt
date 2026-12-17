package app.otohari.listening

import app.otohari.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutBarcodeTest {
    @Test fun homeCodesKeepTheirOwnFormatThroughQrImages() {
        val layout = HomeLayout.restore(shelves = HomeShelf.entries)
        val setup = HomeSetup(HomeArrangement(layout), ShelfDisplay.keys.associateWith { ShelfDisplay(true, 6, 6, 6) })
        val start = HomeSetup(HomeArrangement(HomeLayout.restore()), emptyMap())
        for (code in listOf(setup.order.code, setup.code)) {
            val pixels = LayoutBarcode.render(HomeSetup.QR_PREFIX + code)
            val size = LayoutBarcode.size
            val text = LayoutBarcode.read(size, size, pixels, HomeSetup.QR_PREFIX)
            val value = requireNotNull(start.preview(text.removePrefix(HomeSetup.QR_PREFIX)))
            assertEquals(setup.order, value.order)
            if (code == setup.code) assertEquals(code, value.code)
            else assertEquals(emptyMap<String, ShelfDisplay>(), value.displays)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LayoutBarcode.read(size, size, pixels) }
        }
    }

    @Test fun unicodeThemeNamesSurviveQrSharing() {
        val theme = ThemeDraft.from(DeviceTheme(), true).copy(name = "夜の音楽 🎶")
        val pixels = LayoutBarcode.render(theme.json!!)
        val text = LayoutBarcode.decode(LayoutBarcode.size, LayoutBarcode.size, pixels)
        assertEquals(theme, ThemeDraft.read(text))
    }

    @Test fun exportedImagesSurviveBothWideAndPortraitLayouts() {
        for (wide in listOf(true, false)) for (focus in listOf(true, false)) {
            val grid = PlayerGrid.starter(wide, focus)
            val code = checkNotNull(PlayerLayoutCode.encode(grid))
            val pixels = LayoutBarcode.render(code)
            val value = LayoutBarcode.read(LayoutBarcode.size, LayoutBarcode.size, pixels)
            assertEquals(code, value)
            assertEquals(grid.tiles, PlayerLayoutCode.read(value)?.tiles)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                LayoutBarcode.read(LayoutBarcode.size, LayoutBarcode.size, pixels, HomeSetup.QR_PREFIX)
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun unrelatedQrImageCannotBeImported() {
        LayoutBarcode.read(LayoutBarcode.size, LayoutBarcode.size, LayoutBarcode.render("https://example.invalid"))
    }
}
