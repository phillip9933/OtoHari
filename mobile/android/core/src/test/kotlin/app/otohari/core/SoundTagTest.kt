package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SoundTagTest {
    private val calls = mutableListOf<Request>()
    private fun fixture(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari", { request, _ ->
        val text = responses[calls.size]
        calls += request
        Reply(if (text == "missing") 404 else 200, text.toByteArray())
    }, { 0L }, {}).Session("test", "Phone")

    private val playlist = """{"id":"s","name":"Sound","revision":1,"sort":"title","order":"asc",
        "rule_group":{"match":"all","rules":[],"groups":[{"match":"any","rules":[
        {"field":"sound_tag","op":"is","value":"ambient"},{"field":"sound_tag","op":"is_not","value":"female_vocals"}]}]}}"""

    @Test fun curatedTagsMatchTheDNMaskAndUseStringValues() {
        val slugs = "mellow chill ambient sad happy party dance experimental acoustic instrumental guitar electronic female_vocals male_vocals"
        assertEquals(slugs.split(" "), SoundTag.entries.map { it.key })
        val field = RuleField.SoundTag
        assertEquals(listOf("is", "is_not"), field.operators.toList())
        assertTrue(field.rule().valid)
        for (tag in SoundTag.entries) for (op in field.operators) {
            val rule = AccountRule(field, op, tag.key)
            val expected = JSONObject().put("field", "sound_tag").put("op", op).put("value", tag.key)
            assertEquals(rule, AccountRule.parse(expected))
            assertTrue(expected.similar(rule.wire()))
        }
        for (value in listOf("", " Mellow", "mellow ", "ambient,party", "future", "female vocals")) {
            assertFalse(AccountRule(field, "is", value).valid)
        }
        val rules = AccountRules(listOf(field.rule()))
        for (page in listOf(Destination.Artists, Destination.Albums)) {
            assertFalse(field.available(page, extendedRules = true, soundTags = true))
            assertTrue(runCatching { rules.browseQuery(page) }.isFailure)
        }
    }

    @Test fun tracksPreviewAndPlaylistSaveKeepNestedTagsIntact() = runBlocking {
        val empty = """{"items":[]}"""
        val session = fixture("[$playlist]", empty, empty, playlist)
        val original = session.accountLists()!!.single()
        assertTrue(original.editable)
        val rules = original.definition!!
        assertTrue(rules.usesSoundTags)
        assertEquals("Sound tag is not Female vocals", rules.allRules.last().label())
        val source = BrowseSource(Destination.Tracks, account = rules)
        assertNull(source.devicePlaylist)
        assertFalse(source.canSaveSection)
        assertEquals(rules, source.accountPlaylist)
        source.load(session, HomeLayout.restore())
        session.previewAccount(rules)
        val saved = session.saveAccountList("Sound", rules, original, UUID.randomUUID())
        assertEquals(rules, saved.definition)
        val group = JSONObject(playlist).getJSONObject("rule_group")
        for (i in 1..2) assertTrue(group.similar(JSONObject(calls[i].url.queryParameter("rule_group")!!)))
        assertEquals("PUT", calls.last().method)
        val body = JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertTrue(group.similar(body.getJSONObject("rule_group")))
    }

    @Test fun unknownTagOrFutureParametersStayReadOnly() = runBlocking {
        val future = listOf(playlist.replace("ambient", "future"), playlist.replace("is_not", "similar"),
            playlist.replace("\"ambient\"", "\"ambient\",\"score\":1"))
        val session = fixture(*future.map { "[$it]" }.toTypedArray())
        repeat(future.size) {
            val original = session.accountLists()!!.single()
            assertFalse(original.editable)
            assertNull(original.definition)
            assertTrue(runCatching { session.saveAccountList("Changed", AccountRules(), original, UUID.randomUUID()) }
                .exceptionOrNull() is PlaylistChanged)
        }
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun olderDisabledAndOfflineServersKeepLegacyFilters() = runBlocking {
        val session = fixture("missing", """{"enabled":false}""", """{"enabled":true}""")
        for (expected in listOf(false, false, true, false)) {
            val enabled = runCatching { session.soundStatus().enabled }.getOrDefault(false)
            assertEquals(expected, enabled)
            for (page in listOf(null, Destination.Tracks, Destination.Favorites)) {
                assertEquals(expected, RuleField.SoundTag.available(page, extendedRules = true, soundTags = enabled))
                assertTrue(RuleField.Genre.available(page, extendedRules = false, soundTags = enabled))
            }
            if (enabled) session.offlineOnly = true
        }
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.url.encodedPath.endsWith("/sound/status") })
    }
}
