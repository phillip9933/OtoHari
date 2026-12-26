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
