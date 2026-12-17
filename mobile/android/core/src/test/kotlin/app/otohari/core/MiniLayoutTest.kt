package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class MiniLayoutTest {
    @Test fun defaultAndPartialRecovery() {
        assertEquals(MiniLayout(), MiniLayout.restore("bad data"))
        val value = MiniLayout.restore("""{"artwork":false,"secondary":"artist-album","progress":"true","before":"queue","after":"queue"}""")
        assertEquals(MiniLayout(false, MiniText.Both, false, MiniButton.Queue, MiniButton.None), value)
        assertEquals("Artist · Album", value.secondary.display("Artist", "Album"))
        assertEquals("Album", value.secondary.display("", "Album"))
        assertEquals("", MiniText.Hidden.display("Artist", "Album"))
    }

    @Test fun eitherSideCanTakeTheOtherShortcut() {
        val start = MiniLayout(progress = true).placing(true, MiniButton.Queue)
        val swap = start.placing(false, MiniButton.Queue)
        assertEquals(MiniButton.Next, swap.before)
        assertEquals(start, swap.placing(true, MiniButton.Queue))
        for (left in MiniButton.entries) for (right in MiniButton.entries) {
            val options = start.placing(true, left).placing(false, right)
            assertEquals(right, options.after)
            assertTrue(options.before == MiniButton.None || options.before != right)
            assertEquals(options, MiniLayout.restore(options.encode()))
        }
    }
}
