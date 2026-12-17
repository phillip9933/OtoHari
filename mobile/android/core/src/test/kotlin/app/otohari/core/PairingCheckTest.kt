package app.otohari.core

import kotlinx.coroutines.*
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class PairingCheckTest {
    private val calls = mutableListOf<Request>()
    private fun client(vararg docs: String) = DroppedNeedle("https://example.test/dn", "otohari", { call, _ ->
        val doc = docs[calls.size]
        calls += call
        Reply(doc.toIntOrNull() ?: 200, doc.toByteArray())
    }, { 0L }, {})

    private val yes = """{"device_authorization":true}"""
    private val no = """{"device_authorization":false}"""

    @Test fun mixedRegistrationsAreReadOnly() = runBlocking {
        val check = client(yes, no).codeSignInCheck()
        assertEquals(CodeSignInCheck(true, false), check)
        assertTrue(check.guidance(television = true).contains("otohari-tv"))
        assertEquals(listOf("otohari","otohari-tv"), calls.map { it.url.queryParameter("client_id") })
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/auth/providers" &&
            it.header("Authorization") == null && it.body == null })
    }

    @Test fun adviceFollowsTheDeviceCheckingItsOwnRegistration() {
        for (other in listOf(false, null, true)) {
            val phoneReady = CodeSignInCheck(true, other)
            val tvReady = CodeSignInCheck(other, true)
            assertTrue(phoneReady.guidance(television = false).contains("Continue"))
            assertTrue(tvReady.guidance(television = true).contains("Continue"))
            if (other != true) {
                assertTrue(phoneReady.guidance(television = true).contains("otohari-tv"))
                assertTrue(tvReady.guidance(television = false).contains("otohari "))
            }
        }
    }

    @Test fun absentFlagsAreNotFalse() = runBlocking {
        assertEquals(CodeSignInCheck(null, null), client("{}", "{}").codeSignInCheck())
        assertTrue(CodeSignInCheck(false, false).guidance(television = false).contains("HTTPS"))
    }

    @Test fun invalidOrBlockedDiscoveryCannotAppearDisabled() = runBlocking {
        for (doc in listOf("401", "503", """{"device_authorization":"true"}""", """{"device_authorization":null}""")) {
            calls.clear()
            val error = runCatching { client(doc).codeSignInCheck() }.exceptionOrNull()
            assertTrue(error is LinkFailure)
            assertEquals(1, calls.size)
        }
    }

    @Test fun closingDuringDiscoveryPreventsSecondRequest() = runBlocking {
        val task = launch {
            DroppedNeedle("https://example.test", "otohari-tv", { call, _ ->
                calls += call
                cancel()
                Reply(200, yes.toByteArray())
            }, { 0L }, {}).codeSignInCheck()
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, calls.size)
    }
}
