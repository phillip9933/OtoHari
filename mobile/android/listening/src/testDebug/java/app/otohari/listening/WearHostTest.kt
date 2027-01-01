package app.otohari.listening

import android.os.Looper
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WearHostTest {
    private class RecordingWearTransport : WearTransport {
        val snapshots = mutableListOf<String>()
        var activeListener: WearCommandListener? = null
        var browser: WearLibraryListener? = null

        override fun setLibraryListener(listener: WearLibraryListener?) {
            browser = listener
        }

        override fun publishSnapshot(json: String) {
            snapshots += json
        }

        override fun setCommandListener(listener: WearCommandListener?) {
            activeListener = listener
        }

        fun sendCommandFromWatch(command: WearCommand) {
            activeListener?.onCommand(WearCodec.encodeCommand(command))
        }
    }

    private fun offlineSession(): DroppedNeedle.Session =
        DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(),
            "test",
        ).apply {
            offlineOnly = true
        }

    @Test fun browseIsScopedToOneViewerAndInvalidatedOnLogoutAndOffline() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val album = Pin(Kind.Album, "id", "Pinned")
        val playlist = Pin(Kind.Smart, "mix", "Recent")
        var online = true
        val played = mutableListOf<Pin>()
        val host = WearLibraryHost(scope, { online }, { listOf(album) to listOf(playlist) }) { pin ->
            played.add(pin)
        }
        fun send(node: String, request: String): String {
            var result = ""
            host.onRequest(node, request) { result = it }
            shadowOf(Looper.getMainLooper()).idle()
            return result
        }
        try {
            val one = WearLibrary.decode(send("one", WearLibrary.OPEN))!!
            val two = WearLibrary.decode(send("two", WearLibrary.OPEN))!!
            assertEquals(WearLibrary.STALE, send("one", two.command(1)!!))
            assertTrue(played.isEmpty())
            assertEquals(WearLibrary.PLAYING, send("two", two.command(1)!!))
            assertEquals(WearLibrary.STALE, send("two", two.command(1)!!))
            assertEquals(WearLibrary.PLAYING, send("one", one.command(0)!!))
            val third = WearLibrary.decode(send("one", WearLibrary.OPEN))!!
            online = false
            assertEquals(WearLibrary.OFFLINE, send("one", third.command(1)!!))
            online = true
            assertEquals(WearLibrary.STALE, send("one", third.command(1)!!))
            val logout = WearLibrary.decode(send("two", WearLibrary.OPEN))!!
            host.clear()
            assertEquals(WearLibrary.STALE, send("two", logout.command(1)!!))
            assertEquals(listOf(playlist, album), played)
        } finally {
            host.clear()
            scope.cancel()
        }
    }

    @Test fun pendingPagesNeverEscapeAfterDetach() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val slow = kotlinx.coroutines.CompletableDeferred<Pair<List<Pin>, List<Pin>>>()
        val host = WearLibraryHost(scope, { true }, { slow.await() }) { false }
        val replies = mutableListOf<String>()
        try {
            host.onRequest("node", WearLibrary.OPEN) { replies += it }
            host.clear()
            slow.complete(listOf(Pin(Kind.Album, "secret", "Private")) to emptyList())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(replies.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun detachedBridgeRejectsCommandsAndAttachesCleanly() {
        val transport = RecordingWearTransport()
        val bridge = WearBridge(initialTransport = transport, clock = { 10_000L })

        assertFalse(bridge.isAttached)
        assertFalse(bridge.dispatch(WearCommand.PlayPause))
        assertFalse(bridge.dispatchJson(WearCodec.encodeCommand(WearCommand.Next)))
        assertFalse(bridge.dispatchJson("{bad-json"))
        assertTrue(transport.snapshots.isEmpty())
    }

    @Test fun attachedBridgePublishesBoundedSnapshotsAndExecutesCommands() {
        val context = RuntimeEnvironment.getApplication()
        val session = offlineSession()
        val library = LibraryPlayer(context, session, rememberQueue = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val transport = RecordingWearTransport()
        var fakeNow = 50_000L
        val bridge = WearBridge(initialTransport = transport, clock = { fakeNow })
        val attachment = bridge.attach(context, session, library, scope)
        try {
            assertTrue(bridge.isAttached)
            var reply = ""
            transport.browser!!.onRequest("node", WearLibrary.OPEN) { reply = it }
            assertEquals(WearLibrary.OFFLINE, reply)
            val tracks = (0 until 30).map { i ->
                Track("t$i", "Song $i", "Artist $i", "Album $i", "a$i", 180.0)
            }
            library.play(tracks, 0)
            shadowOf(Looper.getMainLooper()).idle()

            val initial = WearCodec.decodeSnapshot(transport.snapshots.last())
            assertNotNull(initial)
            assertEquals("t0", initial!!.trackId)
            assertEquals("Song 0", initial.title)
            assertTrue(initial.isPlaying)
            assertEquals(180_000L, initial.durationMs)
            assertEquals(WearPlaybackSnapshot.MAX_QUEUE_ITEMS, initial.queue.size)
            assertTrue(initial.queue.first().isCurrent)
            assertEquals(0, initial.queue.first().index)

            // PlayPause toggles playback.
            transport.sendCommandFromWatch(WearCommand.PlayPause)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(library.player.playWhenReady)
            assertFalse(WearCodec.decodeSnapshot(transport.snapshots.last())!!.isPlaying)

            transport.sendCommandFromWatch(WearCommand.PlayPause)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(library.player.playWhenReady)

            // Next / Previous navigation.
            transport.sendCommandFromWatch(WearCommand.Next)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t1", library.current?.id)

            transport.sendCommandFromWatch(WearCommand.Previous)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t0", library.current?.id)

            // JumpToQueueIndex jumps directly and shifts the bounded window with real indices.
            transport.sendCommandFromWatch(WearCommand.JumpToQueueIndex(20))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t20", library.current?.id)
            val jumped = WearCodec.decodeSnapshot(transport.snapshots.last())!!
            assertEquals("t20", jumped.trackId)
            assertEquals(25, jumped.queue.size)
            val currentItem = jumped.queue.firstOrNull { it.isCurrent }
            assertNotNull(currentItem)
            assertEquals(20, currentItem!!.index)
            assertEquals("t20", currentItem.id)

            // Out-of-bounds queue jump is ignored safely.
            transport.sendCommandFromWatch(WearCommand.JumpToQueueIndex(999))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t20", library.current?.id)

            // Guest DJ falls back to OfflineLocal when session.offlineOnly is true.
            transport.sendCommandFromWatch(WearCommand.SetGuestDj(GuestDJMode.Stretch.key))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(GuestDJMode.OfflineLocal, library.guestDJ.value)
            assertEquals(
                GuestDJMode.OfflineLocal.key,
                WearCodec.decodeSnapshot(transport.snapshots.last())!!.guestDj,
            )

            // RequestSync forces a fresh snapshot with updated timestamp.
            val beforeCount = transport.snapshots.size
            fakeNow = 75_000L
            transport.sendCommandFromWatch(WearCommand.RequestSync)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(transport.snapshots.size > beforeCount)
            assertEquals(75_000L, WearCodec.decodeSnapshot(transport.snapshots.last())!!.updatedAtMs)
        } finally {
            attachment.close()
            scope.cancel()
            library.release()
        }
        assertFalse(bridge.isAttached)
        assertTrue(WearCodec.decodeSnapshot(transport.snapshots.last())!!.trackId.isEmpty())
    }

    @Test fun singletonWearHostBridgeSwapsTransportAndRepublishes() {
        val context = RuntimeEnvironment.getApplication()
        val session = offlineSession()
        val library = LibraryPlayer(context, session, rememberQueue = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val transport = RecordingWearTransport()
        val attachment = WearHost.bridge.attach(context, session, library, scope)
        try {
            library.play(listOf(Track("t1", "Solo Track", "Artist", "Album", "a1", 90.0)), 0)
            shadowOf(Looper.getMainLooper()).idle()

            WearHost.setTransport(transport)
            assertTrue(transport.snapshots.isNotEmpty())
            assertEquals("t1", WearCodec.decodeSnapshot(transport.snapshots.last())?.trackId)
        } finally {
            WearHost.setTransport(NoOpWearTransport)
            attachment.close()
            scope.cancel()
            library.release()
        }
    }
}
