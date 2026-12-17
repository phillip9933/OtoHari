package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NameRuleTest {
    private fun row(title: String, artist: String = "Artist", album: String = "Album") =
        JSONObject().put("id", "track").put("title", title).put("artist_name", artist).put("album_title", album)

    @Test fun nameOnlyMatchesTheTitleAndSupportsUnicodeAndNegation() {
        fun matches(field: Condition, title: String) = SmartRules(extras = mapOf(field to " cafe ")).plans().single()
            .matches(row(title, artist = "Café"), null, 0.0)
        assertTrue(matches(Condition.NameContains, "Café del Mar"))
        assertFalse(matches(Condition.NameContains, "Other title"))
        assertFalse(matches(Condition.NameIs, "Café del Mar"))
        assertTrue(matches(Condition.NameIs, "CAFÉ"))
        assertTrue(matches(Condition.NameNot, "Blue"))
        assertFalse(matches(Condition.NameNot, ""))
        assertFalse(Condition.NameContains.valid("  "))
        assertFalse(Condition.NameContains.valid("a".repeat(151)))
    }

    @Test fun titlePrefilterDoesNotReplaceSearchOrLimitAlternativeMatches() {
        val title = SmartRules(extras = mapOf(Condition.NameContains to "Café Moonlight"))
        val other = SmartRules(extras = mapOf(Condition.NotGenre to "Rock"))
        val rules = SmartRules(groups = listOf(SmartRules(groups = listOf(title, other))))
        val plan = SmartMerge(rules)
        assertEquals("moonlight", plan.main.params["q"])
        assertEquals("moonlight", plan.others.values.single().params["q"])
        assertFalse(plan.matches(row("Other", "Café Moonlight"), null, 0.0))
        assertTrue(plan.matches(row("Café Moonlight"), null, 0.0))
        assertEquals("search", SmartMerge(rules.within(false, "search")).main.params["q"])
        assertNull(SmartMerge(rules.groups.single().copy(any = true)).main.params["q"])
        assertNull(SmartMerge(SmartRules(extras = mapOf(Condition.NameNot to "Blue"))).main.params["q"])
        assertNull(SmartMerge(SmartRules(extras = mapOf(Condition.NameIs to "Hi"))).main.params["q"])
    }

    @Test fun mixedConditionsHonorMatchModeAndCheckTitleLocally() {
        val rules = SmartRules(extras = mapOf(Condition.NameIs to "Blue", Condition.AlbumNot to "Hits",
            Condition.ArtistContains to "team"))
        val all = rules.plans().single()
        val any = rules.copy(any = true).plans().single()
        assertEquals("blue", all.params["q"])
        assertNull(any.params["q"])
        assertTrue(all.matches(row("Blue", "My Team"), null, 0.0))
        assertFalse(all.matches(row("Blue", "My Team", "Hits"), null, 0.0))
        assertTrue(any.matches(row("Blue", "Artist", "Hits"), null, 0.0))
        assertFalse(any.matches(row("Red", "Artist", "Hits"), null, 0.0))
        assertNull(rules.accountRules())
    }

    @Test fun repeatedNamesInGroupsUseSameSemanticsOnlineAndOnDevice() {
        val group = SmartRules(any = true, groups = listOf("blue", "red").map {
            SmartRules(extras = mapOf(Condition.NameContains to it))
        })
        val rules = SmartRules(TrackFilter(favorites = true), groups = listOf(group))
        val merge = SmartMerge(rules)
        assertEquals("true", merge.main.params["favorites"])
        assertTrue(merge.matches(row("Dark blue"), null, 0.0))
        assertTrue(merge.matches(row("Red"), null, 0.0))
        assertFalse(merge.matches(row("Green"), null, 0.0))
        val section = FilteredSection(name = "Colors", rules = rules.copy(filter = TrackFilter()))
        assertEquals(section, FilteredSection.decode(FilteredSection.encode(listOf(section))).single())
        assertTrue(section.rules.canEvaluateSaved())
        val files = listOf("Dark blue", "Red", "Green").map { Track(it, it, "Blue", "Album", "album") }
        assertEquals(listOf("Dark blue", "Red"), section.savedIDs(files, FeedbackLedger()) { error("Missing predicate") })
    }
}
