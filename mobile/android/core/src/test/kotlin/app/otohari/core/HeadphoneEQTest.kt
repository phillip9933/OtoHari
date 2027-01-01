package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class HeadphoneEQTest {
    @Test fun matchesLocallyWithoutLettingTheIndexChooseAnOrigin() {
        val models = HeadphoneModel.parse("""
            - [Sample WH-100 ANC](./Lab/over-ear/Sample%20WH-100%20ANC)
            - [Sample WH-100](./Lab/over-ear/Sample%20WH-100)
            - [Bad](https://other.invalid/x)
            - [Bad](./%2e%2e/test/Bad)
            - [Other](./Lab/test/Bad)
            - [Bad](./Lab/test%2Fmore/Bad)
        """.trimIndent())
        assertEquals(2, models.size)
        val match = HeadphoneModel.search(models, "wh100").first()
        assertEquals("Sample WH-100", match.name)
        assertEquals("raw.githubusercontent.com", match.url.host)
        assertEquals("Sample WH-100 FixedBandEQ.txt", match.url.pathSegments.last())
        assertTrue(HeadphoneModel.search(models, "My Nickname").isEmpty())
    }

    @Test fun rejectsPartialAndMismatchedFilters() {
        val bands = SoundSettings.bands.mapIndexed { i, hz -> ParametricEQ.Band(i + 1, true, hz.toDouble(), 1.1, 1.41) }
        assertThrows(IllegalArgumentException::class.java) { HeadphoneEQ("Partial", ParametricEQ(-2.0, bands.drop(1))) }
        assertThrows(IllegalArgumentException::class.java) { HeadphoneEQ("Mismatched", ParametricEQ(-2.0, bands.reversed())) }
        val model = HeadphoneEQ("Compatible", ParametricEQ(-2.0, bands))
        assertEquals(1.1, model.profile.bands.last().gainDB, 1e-6)
    }
}
