package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerCapabilitiesTest {
    @Test fun unknownAndOlderVersionsDoNotEnableWrites() {
        listOf("", "3.5.99", "3.6", "3.6.0-dev", "3.6.0.1", "x3.6.0").forEach { assertFalse(supports36Contract(it)) }
        listOf("3.6.0", "v3.6.1", "3.10.0+local").forEach { assertTrue(supports36Contract(it)) }
    }

    @Test fun measurementsRequireSupportAndRoundTripWithoutSoundIndex() {
        val fields = RuleField.entries.filter { it.mastering }
        assertEquals(5, fields.size)
        for (field in fields) {
            assertFalse(field.available(null, true, false))
            assertTrue(field.available(null, true, false, true))
            assertFalse(field.available(Destination.Albums, true, true, true))
            assertTrue(field.rule().valid)
        }
        val row = JSONObject("""{"sort":"dynamic_range","order":"desc","rule_group":{"match":"all","rules":[
          {"field":"dynamic_range","op":"at_least","value":10},{"field":"loudness_range","op":"is","value":6},
          {"field":"plr","op":"at_most","value":60}],"groups":[{"match":"any","rules":[
          {"field":"true_peak","op":"between","min":-60,"max":-1},{"field":"audio_health","value":"verified_lossless"}]}]}}""")
        val rules = AccountRules.parse(row)
        assertTrue(rules.usesMeasurements)
        assertFalse(rules.usesSoundTags)
        assertTrue(row.similar(rules.snapshot()))
        assertFalse(AccountRule(RuleField.TruePeak, "between", "-2", "").valid)
        assertFalse(AccountRule(RuleField.TruePeak, "at_most", "13").valid)
        assertFalse(AccountRule(RuleField.AudioHealth, "unknown").valid)
    }

    @Test fun onlyUnrestrictedServerSelectionsWidenSimilarityScope() = runBlocking {
        val queries = mutableListOf<String?>()
        val api = DroppedNeedle("https://example.test", "otohari", { request, _ ->
            val text = if (request.url.encodedPath.endsWith("/me")) {
                val approval = queries.isNotEmpty()
                """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":$approval}"""
            } else {
                queries += request.url.queryParameter("view")
                """{"tracks":[{"track_id":"d","playable":false},{"track_id":"x","place":"yours","playable":true}]}"""
            }
            Reply(200, text.toByteArray())
        }, { 0L }, {}).Session("secret", "Phone")
        api.refreshAccess()
        assertEquals("x", api.soundMatches("s", place = AlbumPlace.Server).single().track.id)
        api.soundMatches("s")
        api.refreshAccess()
        api.soundMatches("s", place = AlbumPlace.Server)
        assertEquals(listOf("server", null, null), queries)
    }
}
