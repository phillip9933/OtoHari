package app.otohari.listening

import android.os.Looper
import app.otohari.core.DroppedNeedle
import app.otohari.core.GuestDJMode
import app.otohari.core.Track
import app.otohari.listening.TaskerBridge.Command
import app.otohari.listening.TaskerBridge.EventKind
import app.otohari.listening.TaskerBridge.PlaybackSnapshot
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
class TaskerBridgeTest {
    private fun offlineSession(): DroppedNeedle.Session =
        DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(),
            "test",
        ).apply {
            offlineOnly = true
        }

    @Test fun disabledBridgeSuppressesDispatchAndEvents() {
        val context = RuntimeEnvironment.getApplication()
        val session = offlineSession()
        val library = LibraryPlayer(context, session, rememberQueue = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val events = mutableListOf<Pair<EventKind, PlaybackSnapshot>>()
        val bridge = TaskerBridge(isEnabled = { false }, emitEvent = { kind, snap -> events += kind to snap })
        val attachment = bridge.attach(context, session, library, scope)
        try {
            assertTrue(bridge.isAttached)
            library.play(listOf(Track("t1", "Song One", "Artist A", "Album A", "a1", 120.0)), 0)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(bridge.dispatch(Command.PlayPause))
            assertTrue(events.isEmpty())
        } finally {
            attachment.close()
            scope.cancel()
            library.release()
        }
        assertFalse(bridge.isAttached)
    }

    @Test fun attachedBridgeRoutesTransportGuestDjAndSleepAndEmitsSanitizedSnapshots() {
        val context = RuntimeEnvironment.getApplication()
        val session = offlineSession()
        val library = LibraryPlayer(context, session, rememberQueue = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val events = mutableListOf<Pair<EventKind, PlaybackSnapshot>>()
        val bridge = TaskerBridge(isEnabled = { true }, emitEvent = { kind, snap -> events += kind to snap })
        val attachment = bridge.attach(context, session, library, scope)
        try {
            val first = Track("t1", "First Song", "Artist A", "Album A", "a1", 180.0)
            val second = Track("t2", "Second Song", "Artist B", "Album B", "a2", 210.0)
            library.play(listOf(first, second), 0)
            shadowOf(Looper.getMainLooper()).idle()

            val trackChange = events.lastOrNull { it.first == EventKind.TrackChanged }?.second
            assertNotNull(trackChange)
            assertEquals("t1", trackChange!!.trackId)
            assertEquals("First Song", trackChange.title)
            assertEquals("Artist A", trackChange.artist)
            assertEquals("Album A", trackChange.album)
            assertEquals(180_000L, trackChange.durationMs)
            assertTrue(events.last { it.first == EventKind.PlaybackStateChanged }.second.isPlaying)
            assertFalse(trackChange.isFavorite)
            assertEquals(0, trackChange.rating)
            assertEquals(GuestDJMode.Off.key, trackChange.guestDj)

            // Pause & resume via Tasker commands.
            assertTrue(bridge.dispatch(Command.Pause))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(library.player.playWhenReady)
            assertFalse(events.last { it.first == EventKind.PlaybackStateChanged }.second.isPlaying)

            assertTrue(bridge.dispatch(Command.Play))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(library.player.playWhenReady)

            // Next / Previous navigation.
            assertTrue(bridge.dispatch(Command.Next))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t2", library.current?.id)
            assertEquals("t2", events.last { it.first == EventKind.TrackChanged }.second.trackId)

            assertTrue(bridge.dispatch(Command.Previous))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("t1", library.current?.id)

            // Guest DJ falls back to OfflineLocal when session.offlineOnly is true.
            assertTrue(bridge.dispatch(Command.SetGuestDj(GuestDJMode.Stretch)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(GuestDJMode.OfflineLocal, library.guestDJ.value)
            assertEquals(
                GuestDJMode.OfflineLocal.key,
                events.last { it.first == EventKind.PlaybackStateChanged }.second.guestDj,
            )

            library.connectQueue("test-listener")
            val output = library.preferences.equalizer.value.curve
            assertTrue(bridge.dispatch(Command.SetMusicEq("Rock")))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Rock", library.preferences.equalizer.value.music)
            assertEquals(output, library.preferences.equalizer.value.curve)
            assertTrue(bridge.dispatch(Command.SetMusicEq(null)))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(library.preferences.equalizer.value.music)
            assertEquals(output, library.preferences.equalizer.value.curve)

            // Sleep timer by minutes, end-of-track, and cancel.
            assertTrue(bridge.dispatch(Command.SetSleepTimer(minutes = 15, endOfTrack = false)))
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(library.sleep.label.value)

            assertTrue(bridge.dispatch(Command.SetSleepTimer(minutes = null, endOfTrack = true)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, library.sleep.remainingTracks.value)

            assertTrue(bridge.dispatch(Command.SetSleepTimer(minutes = 0, endOfTrack = false)))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(library.sleep.label.value)
            assertEquals(0, library.sleep.remainingTracks.value)

            // Stop pauses and stops playback.
            assertTrue(bridge.dispatch(Command.Stop))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(library.player.playWhenReady)
        } finally {
            attachment.close()
            scope.cancel()
            library.release()
        }
    }
}
