package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class SeekPreviewTest {
    @Test fun previewIsBoundedAndRequiresAChange() {
        val preview = SeekPreview(14000, 40000)
        assertNull(preview.commit(preview.initial, 40000))
        assertEquals(9000, preview.move(preview.initial, false, false))
        assertEquals(0, preview.move(preview.initial, false, true))
        assertEquals(39999, preview.move(preview.initial, true, true))
        assertNull(preview.commit(39000, 32000))
        assertEquals(9000L, preview.commit(9000, 40000))
    }
}
