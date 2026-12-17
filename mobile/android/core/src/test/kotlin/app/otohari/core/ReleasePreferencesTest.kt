package app.otohari.core

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleasePreferencesTest {
    private val admin = """{"role":"admin","id":"listener"}"""
    private val releases = """{"primary_types":["album","ep"],"secondary_types":["studio"]}"""
    private val editions = """{"status_order":["official","custom"],"format_order":["cd","vinyl"],
        "countries":["JP","XW"],"avoid_types":["live"],"date":"earliest","version":"any","manage_unconfirmed":false}"""
    private var me = admin
    private var changeAfterRead: String? = null
    private var record = releases
    private var readStatus = 200
    private var writeStatus = 200
    private var echo = true
    private val writes = mutableListOf<JSONObject>()
    private val paths = mutableListOf<String>()

    private fun session() = DroppedNeedle("https://example.test/sub/dn", "otohari", { request, _ ->
        val path = request.url.encodedPath
        paths += path
        when {
            path == "/sub/dn/api/v3/me" -> Reply(200, me.toByteArray())
            request.method == "GET" -> {
                changeAfterRead?.let { me = it }
                Reply(readStatus, record.toByteArray())
            }
            request.method == "PUT" -> {
                assertEquals("application/json", request.body!!.contentType().toString())
                val json = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                writes += JSONObject(json)
                Reply(writeStatus, (if (echo) json else record).toByteArray())
            }
            else -> error("Unexpected request")
        }
    }, { 0L }, {}).Session("fixture", "phone")

    @Test fun mergesReleaseEditsIntoCurrentWebOrderWithoutRemovingUnknownData() = runBlocking {
        val api = session()
        val initial = requireNotNull(api.releasePreferences(false))
        record = """{"primary_types":["future","ep","album"],"secondary_types":["live"],"new":{"keep":true}}"""
        val draft = initial.copy(primaryTypes = listOf("ep", "single"), secondaryTypes = listOf("studio", "remix"))
        val saved = api.saveReleasePreferences(initial, draft)
        assertEquals(listOf("future", "ep", "single"), saved.primaryTypes)
        assertEquals(listOf("live", "remix"), saved.secondaryTypes)
        assertTrue(writes.single().getJSONObject("new").getBoolean("keep"))
        assertFalse(writes.single().has("countries"))
        assertEquals("/sub/dn/api/v3/settings/preferences", paths.last())
        record = writes.single().toString()
        assertEquals(saved, api.saveReleasePreferences(initial, draft))
        assertEquals(1, writes.size)
    }

    @Test fun editionOrderPersistsAlongsideNewServerFieldsAndUnrelatedChanges() = runBlocking {
        record = editions
        val api = session()
        val initial = requireNotNull(api.releasePreferences(true))
        record = editions.replace("earliest", "latest").replace("\"live\"", "\"demo\",\"live\"")
        val draft = initial.copy(manageUnconfirmed = true, statusOrder = listOf("custom", "official"),
            formatOrder = listOf("vinyl", "cd", "other format"), countries = listOf("XW", "US"),
            version = "deluxe", avoidTypes = listOf("remix"))
        val saved = api.saveReleasePreferences(initial, draft)
        assertEquals(draft.copy(date = "latest", avoidTypes = listOf("demo", "remix")), saved)
        assertEquals("/sub/dn/api/v3/settings/edition-preferences", paths.last())
        assertTrue(writes.single().getBoolean("manage_unconfirmed"))
        assertEquals("XW", ReleasePreferences.countryOptions.first())
        assertEquals(252, ReleasePreferences.countryOptions.distinct().size)
    }

    @Test fun orderAndScalarConflictsAreNotOverwritten() = runBlocking {
        record = editions
        val api = session()
        val first = requireNotNull(api.releasePreferences(true))
        record = editions.replace("earliest", "latest").replace("vinyl", "cassette")
        for (edit in listOf(first.copy(date = "any"), first.copy(formatOrder = listOf("vinyl", "cd")))) {
            assertTrue(runCatching { api.saveReleasePreferences(first, edit) }.exceptionOrNull() is AnswerChanged)
        }
        assertTrue(writes.isEmpty())
    }

    @Test fun unsupportedFieldsMissingAndInvalidDataFailClosed() = runBlocking {
        val api = session()
        readStatus = 404
        assertNull(api.releasePreferences(true))
        readStatus = 200
        record = editions.replace("false", "0")
        assertTrue(runCatching { api.releasePreferences(true) }.isFailure)
        record = JSONObject(editions).apply { remove("manage_unconfirmed") }.toString()
        val old = requireNotNull(api.releasePreferences(true))
        assertNull(old.manageUnconfirmed)
        for (bad in listOf(old.copy(manageUnconfirmed = true), old.copy(version = "invalid"),
            old.copy(countries = listOf("J1")), old.copy(statusOrder = listOf("日".repeat(22))),
            old.copy(formatOrder = (0..32).map(Int::toString)), old.copy(countries = listOf("US", "US")))) {
            assertTrue(runCatching { api.saveReleasePreferences(old, bad) }.isFailure)
        }
        api.saveReleasePreferences(old, old.copy(countries = emptyList()))
        assertFalse(writes.single().has("manage_unconfirmed"))
    }

    @Test fun rechecksAdminIdentityBeforeEachReadAndWrite() = runBlocking {
        val api = session()
        me = """{"role":"user","id":"listener"}"""
        assertTrue(runCatching { api.releasePreferences(false) }.isFailure)
        assertEquals(listOf("/sub/dn/api/v3/me"), paths)
        me = admin
        val original = requireNotNull(api.releasePreferences(false))
        val edit = original.copy(primaryTypes = emptyList())
        assertTrue(runCatching { session().saveReleasePreferences(original, edit) }.isFailure)
        changeAfterRead = admin.replace("listener", "someone-else")
        assertTrue(runCatching { api.saveReleasePreferences(original, edit) }.exceptionOrNull() is AnswerChanged)
        me = admin
        changeAfterRead = """{"role":"listener","id":"listener"}"""
        assertTrue(runCatching { api.saveReleasePreferences(original, edit) }.isFailure)
        api.offlineOnly = true
        val count = paths.size
        assertTrue(runCatching { api.releasePreferences(false) }.isFailure)
        assertEquals(count, paths.size)
        assertTrue(writes.isEmpty())
    }

    @Test fun rejectsStaleOrUnappliedResponsesWithoutRetrying() = runBlocking {
        val api = session()
        val initial = requireNotNull(api.releasePreferences(false))
        echo = false
        for (status in listOf(409, 412, 200)) {
            writeStatus = status
            assertTrue(runCatching {
                api.saveReleasePreferences(initial, initial.copy(primaryTypes = emptyList()))
            }.exceptionOrNull() is AnswerChanged)
        }
        assertEquals(3, writes.size)
    }
}
