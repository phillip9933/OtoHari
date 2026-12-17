package app.otohari.core

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SessionJournalTest {
    private val client = "otohari-tv"
    private val host = DroppedNeedle("https://one.example/dn", client).withProxy("fixture-id", "fixture-secret")
    private val a = host.Session("token", "TV")
    private val b = DroppedNeedle("https://two.example/base", client).Session("token", "TV")
    private fun SessionJournal.bytes(): ByteArray? {
        var data: ByteArray? = null
        write { data = it?.copyOf() }
        return data
    }
    private fun saved() = SessionJournal.read(null, client).apply { pair(a, true) }
    private fun SessionJournal.reload() = SessionJournal.read(bytes(), client)

    @Test fun legacySessionBecomesPendingWithoutRestoringLogin() {
        lateinit var legacy: ByteArray
        a.saveToVault { legacy = it.copyOf() }
        val vault = SessionJournal.read(legacy, client)
        assertEquals(a.offlineScope, vault.active?.offlineScope)
        vault.signOut(a, 100)
        val restored = vault.reload()
        assertNull(restored.active)
        assertEquals("https://one.example/dn/profile#sessions", restored.pending.single().page)
        assertThrows(SignOutPending::class.java) { restored.pair(host.Session("token", "Renamed"), false) }
        assertThrows(SignOutPending::class.java) { restored.pair(a, true) }
        assertThrows(Exception::class.java) { SessionJournal.read(restored.bytes(), "otohari") }
    }

    @Test fun lateCompletionPreservesNewServerAndNewWork() {
        val state = saved()
        state.signOut(a, 1)
        val first = state.pending.single().id
        state.pair(b, true)
        val updated = state.reload()
        assertThrows(Exception::class.java) { updated.signOut(a, 2) }
        assertTrue(updated.complete(first))
        assertEquals(b.offlineScope, updated.reload().active?.offlineScope)
        updated.signOut(b, 3)
        assertFalse(updated.complete(first))
        assertEquals("https://two.example/base/profile#sessions", updated.reload().pending.single().page)
    }

    @Test fun temporaryLoginNeverPersistsAndExpiryIsAbsolute() {
        val state = saved()
        state.signOut(a, 10)
        state.pair(b, false)
        assertNull(state.reload().active)
        assertFalse(state.prune(9 + 2_592_000_000L))
        assertTrue(state.prune(10 + 2_592_000_000L))
        assertNull(state.bytes())
    }

    @Test fun boundedQueueNeverDiscardsAnotherLogout() {
        val state = SessionJournal.read(null, client)
        repeat(16) {
            val account = host.Session("t$it", "TV")
            state.pair(account, true)
            state.signOut(account, 1)
        }
        assertThrows(Exception::class.java) { state.pair(b, true) }
        assertEquals(16, state.reload().pending.size)
        state.pair(b, false)
        assertNull(state.active)
    }

    @Test fun retriesUseOriginalProxyAndRequireLogoutConfirmation() = runBlocking {
        val replies = ArrayDeque(listOf(401, 200, 204))
        val source = DroppedNeedle("https://one.example/dn", client, { call, _ ->
            assertEquals("POST", call.method)
            assertEquals("https://one.example/dn/api/v3/auth/logout", call.url.toString())
            assertEquals("Bearer fixture", call.header("Authorization"))
            assertEquals("fixture-secret", call.header("CF-Access-Client-Secret"))
            Reply(replies.removeFirst(), byteArrayOf())
        }, { 0L }, {}).withProxy("fixture-id", "fixture-secret").Session("fixture", "TV")
        val state = SessionJournal.read(null, client)
        state.pair(source, true)
        state.signOut(source, 10)
        state.pair(b, true)
        repeat(2) {
            try { state.pending.single().revoke(); fail("Expected an unconfirmed logout") }
            catch (_: java.io.IOException) {}
            assertEquals(1, state.reload().pending.size)
        }
        val job = state.pending.single()
        job.revoke()
        assertTrue(state.complete(job.id))
        assertTrue(replies.isEmpty())
        assertEquals(b.offlineScope, state.reload().active?.offlineScope)
    }
}
