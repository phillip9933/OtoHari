package app.otohari.core

import java.net.ConnectException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OfflineModeTest {
    private val calls = mutableListOf<String>()
    private val api = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        calls += call.url.encodedPath
        if (call.url.encodedPath.endsWith("/logout")) Reply(204, byteArrayOf())
        else Reply(200, """{"conversion":"original"}""".toByteArray())
    }, { 0L }, {})
    private val phone = api.Session("first", "Phone")
    private val song = Track("a","Song","Band","Album","x")

    @Test fun onlyRememberedListenerIsRestrictedAndCanStillSignOut() = runBlocking {
        phone.offlineOnly = true
        val key = "pins.v1." + "a".repeat(64)
        val profile = resolveProfile({ phone.conversionState() }, { key })
        assertEquals(ListenerProfile(key, true), profile)
        assertTrue(runCatching { phone.tracks(false) }.exceptionOrNull() is ConnectException)
        assertTrue(runCatching { phone.downloadRequest(song) }.exceptionOrNull() is ConnectException)
        assertThrows(ConnectException::class.java) { phone.requireStreaming() }
        assertTrue(calls.isEmpty())
        val second = api.Session("second", "Phone")
        assertNotEquals(phone.offlineScope, second.offlineScope)
        assertEquals("original", second.conversionState())
        phone.offlineOnly = false
        phone.requireStreaming()
        assertEquals("original", phone.conversionState())
        phone.offlineOnly = true
        phone.revoke()
        assertEquals(3, calls.size)
        assertEquals("/dn/api/v3/auth/logout", calls.last())
    }

    @Test fun cachedProfileOnlyDelaysHistoryForThisListenerUntilAWorkingRead() = runBlocking {
        var status = 503
        val dn = DroppedNeedle("https://music.example/dn", "otohari", { _, _ ->
            Reply(status, """{"id":"listener"}""".toByteArray())
        }, { 0L }, {})
        val listener = dn.Session("token", "Phone")
        listener.onProfileRestored(ListenerProfile("cached", true))
        assertTrue(listener.usingCachedProfile.value)
        assertFalse(listener.offlineOnly)
        assertTrue(runCatching { listener.homeKey() }.isFailure)
        status = 200
        dn.Session("another", "Phone").homeKey()
        assertTrue(listener.usingCachedProfile.value)
        listener.recheckCachedProfile()
        assertFalse(listener.usingCachedProfile.value)
        listener.offlineOnly = true
        listener.onProfileRestored(ListenerProfile("cached", true))
        assertFalse(listener.usingCachedProfile.value)
        assertTrue(listener.offlineOnly)
    }

    @Test fun goingOfflineWhileAwaitingPermissionStopsTheFileRequest() = runBlocking {
        lateinit var listener: DroppedNeedle.Session
        listener = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            assertTrue(request.url.encodedPath.endsWith("/download/access"))
            listener.offlineOnly = true
            Reply(200, """{"allowed":true}""".toByteArray())
        }, { 0L }, {}).Session("token", "Phone")
        assertTrue(runCatching { listener.downloadRequest(song) }.exceptionOrNull() is ConnectException)
    }

    @Test fun recentlyPlayedUsesOnlyCompletedFilesAndKeepsAlbumOrder() = runBlocking {
        phone.offlineOnly = true
        val files = listOf(song.copy(id = "a", albumId = "album", trackNumber = 2),
            song.copy(id = "b", albumId = "album", trackNumber = 1), song.copy(id = "c", albumId = "other"))
        val saved = DownloadedLibrary(files, null, FeedbackLedger(), listOf("missing", "a", "c", "a"))
        val layout = HomeLayout.restore(emptyList(), shelves = listOf(HomeShelf.Played, HomeShelf.Listens))
        assertEquals(listOf("a", "c"), saved.contents(LibraryBlock.Played).songs.map { it.id })
        val home = saved.home(layout)
        assertEquals(listOf(listOf("b","a"), listOf("c")), home.first().page!!.picks.map { it.tracks.map { t -> t.id } })
        assertEquals(listOf("a","c"), home[1].files!!.songs().map { it.id })
        val car = QuickMusic.Files().load(phone, layout, saved).first().folder!!.load(phone, layout, saved)
        assertEquals(listOf("a","c"), car.map { it.selection!!.song.id })
        assertTrue(car.all { it.selection!!.downloaded })
        assertTrue(calls.isEmpty())
    }

    @Test fun offlineCarAndVoiceOnlyUseDownloadedTracks() = runBlocking {
        val saved = DownloadedLibrary(listOf(song, Track("b","Other","Unknown","Album","x")), null, FeedbackLedger())
        val layout = HomeLayout.restore(emptyList())
        phone.offlineOnly = true
        val root = QuickMusic.carRoots(4, true, true).single()
        assertTrue(root.folder is QuickMusic.Files)
        assertTrue(QuickMusic.carRoots(4, false, true).isEmpty())
        val fresh = root.folder!!.load(phone, layout, saved)
        val stale = QuickMusic.Library.load(phone, layout, saved)
        assertEquals(fresh.map { it.title }, stale.map { it.title })
        val match = QuickMusic.voice(" bAnD ").load(phone, layout, saved).single().selection!!
        assertTrue(match.downloaded)
        assertEquals(song.id, match.song.id)
        assertTrue(QuickMusic.voice("missing").load(phone, layout, saved).isEmpty())
        assertEquals(2, QuickMusic.voice("").load(phone, layout, saved).count { it.selection?.downloaded == true })
        assertTrue(calls.isEmpty())
    }
}
