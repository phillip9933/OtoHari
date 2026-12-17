package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EarlierSignInTest {
    @Test fun startupLooksForLegacyDataOnlyInsideTheOriginalApp() {
        assertTrue(EarlierSignIn.hasLegacyContainer("app.droppedneedle.mobile"))
        assertFalse(EarlierSignIn.hasLegacyContainer("app.otohari.phone"))
        assertFalse(EarlierSignIn.hasLegacyContainer("app.droppedneedle.mobile.preview"))
    }

    private val address = "https://music.example/sub/dn"
    private val proxy = "capacitor-storage_dn.mobile.cloudflare.$address"
    private val active get() = JSONObject().put("userId", "one").put("displayName", "Mara")
        .put("serverUrl", address).put("token", "old-token")
    private fun encoded(value: JSONObject) = JSONObject.quote(value.toString())
    private val values = mutableMapOf(EarlierSignIn.KEY to encoded(active))
    private val calls = mutableListOf<Request>()
    private fun client(owner: String = "one", change: () -> Unit = {}) =
        DroppedNeedle(address, "otohari", { call, _ ->
            calls += call
            change()
            Reply(200, JSONObject().put("id", owner).put("display_name", "Renamed").toString().toByteArray())
        }, { 0L }, {})

    @Test fun plainOrWrappedAndProxyGoToExactServerOnly() = runBlocking {
        val plain = EarlierSignIn.review(values::get)!!
        assertFalse(plain.usesProxy)
        val pending = JSONArray().put(JSONObject().put("serverUrl", address).put("token", "other-token"))
        values[EarlierSignIn.KEY] = encoded(JSONObject().put("active", active).put("revocations", pending))
        values[proxy] = encoded(JSONObject().put("clientId", "proxy-user").put("clientSecret", "proxy-pass"))
        val login = EarlierSignIn.review(values::get)!!
        assertEquals(address, login.address)
        assertEquals("Mara", login.listener)
        assertTrue(login.usesProxy)
        assertFalse(login.toString().contains("old-token"))
        assertTrue(calls.isEmpty())
        val verified = login.verify("phone", values::get, client())
        val call = calls.single()
        assertEquals("$address/api/v3/me", call.url.toString())
        assertEquals("GET", call.method)
        assertEquals("Bearer old-token", call.header("Authorization"))
        assertEquals("proxy-user", call.header("CF-Access-Client-Id"))
        assertEquals("proxy-pass", call.header("CF-Access-Client-Secret"))
        verified.saveToVault { data ->
            val saved = JSONObject(data.decodeToString())
            assertEquals("otohari", saved.get("client"))
            assertEquals("old-token", saved.get("token"))
            assertEquals("proxy-pass", saved.getJSONObject("proxy").get("secret"))
            assertEquals(verified.offlineScope, DroppedNeedle.restore(data, "otohari").offlineScope)
        }
    }

    @Test fun revokingAndMissingLoginsNeverOfferARecovery() {
        val row = JSONObject().put("active", active).put("revocations", JSONArray().put(active))
        values[EarlierSignIn.KEY] = encoded(row)
        assertNull(EarlierSignIn.review(values::get))
        values[EarlierSignIn.KEY] = encoded(row.put("active", JSONObject.NULL))
        assertNull(EarlierSignIn.review(values::get))
        assertNull(EarlierSignIn.review { null })
    }

    @Test fun malformedOrAmbiguousInputsFailClosed() {
        for (bad in listOf(active.toString(), encoded(active) + "garbage",
            encoded(active.put("token", " bad")), encoded(active.put("userId", "")),
            encoded(active.put("active", active)), encoded(active.put("revocations", true)),
            encoded(active.put("serverUrl", "http://music.example")),
            encoded(active.put("serverUrl", "https://name@music.example")),
            encoded(active.put("serverUrl", "$address?changed")),
            encoded(active.put("serverUrl", "$address/../another")))) {
            values[EarlierSignIn.KEY] = bad
            assertTrue(runCatching { EarlierSignIn.review(values::get) }.isFailure)
        }
        values[EarlierSignIn.KEY] = encoded(active)
        values[proxy] = encoded(JSONObject().put("clientId", "invalid"))
        assertTrue(runCatching { EarlierSignIn.review(values::get) }.isFailure)
    }

    @Test fun ownerAndSessionMustStillMatchWhenVerificationFinishes() = runBlocking {
        val proposal = EarlierSignIn.review(values::get)!!
        values[EarlierSignIn.KEY] = encoded(active.put("token", "different"))
        assertTrue(runCatching { proposal.verify("phone", values::get, client()) }.isFailure)
        assertTrue(calls.isEmpty())
        values[EarlierSignIn.KEY] = encoded(active)
        assertTrue(runCatching { proposal.verify("phone", values::get, client("two")) }.isFailure)
        assertTrue(runCatching { proposal.verify("phone", values::get, client { values.clear() }) }.isFailure)
        assertEquals(2, calls.size)
    }
}
