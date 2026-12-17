package app.otohari.listening

import app.otohari.core.QuickMusic
import org.junit.Assert.*
import org.junit.Test

class CarRowsTest {
    private val roots = QuickMusic.carRoots(4, true)

    @Test fun onlyIssuedHandlesSurviveUntilClose() {
        val catalog = CarRows()
        val first = catalog.publish(roots).first().first
        assertSame(roots.first(), catalog[first])
        assertNull(catalog["https://example.test/dn/song"])
        assertNull(catalog["1"])
        assertNull(CarRows()[first])
        catalog.clear()
        assertNull(catalog[first])
        assertNotEquals(first, catalog.publish(roots).first().first)
    }

    @Test fun evictionKeepsRootsAndRecentlyVisitedItems() {
        val catalog = CarRows()
        val pinned = catalog.publish(roots, root = true)
        val first = catalog.publish(roots)
        repeat(127) { catalog.publish(roots) }
        assertSame(roots.first(), catalog[first.first().first])
        catalog.publish(roots.take(1))
        assertSame(roots.first(), catalog[first.first().first])
        assertNull(catalog[first[1].first])
        assertEquals(pinned, catalog.publish(roots, root = true))
        assertSame(roots.first(), catalog[pinned.first().first])
    }
}
