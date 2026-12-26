package app.otohari.listening

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.otohari.core.CarAction
import app.otohari.core.CarLayout
import app.otohari.core.DroppedNeedle
import app.otohari.core.GuestDJMode
import app.otohari.core.Track
import app.otohari.playback.LibraryPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoMediaButtonTest {
    private fun testAccount(offlineOnly: Boolean = false): DroppedNeedle.Session =
        DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(),
            "test",
        ).apply {
            this.offlineOnly = offlineOnly
        }

    @Test fun steeringWheelLegacyMediaButtonIsNotSwallowedWhenUntrusted() {
        val context = RuntimeEnvironment.getApplication()
        val account = testAccount()
        val library = LibraryPlayer(context, account, rememberQueue = false)
        val dummyPlayer = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
        val session = MediaSession.Builder(context, dummyPlayer).setId("auto-key-test").build()
        try {
            val callback = TransportOnly(library, television = false)
            // Matches Media3 1.8.0 MediaSessionLegacyStub.onMediaButtonEvent which passes trusted = false.
            val legacyController = ControllerInfo.createTestOnlyControllerInfo(
                "com.google.android.projection.gearhead",
                9999,
                10123,
                ControllerInfo.LEGACY_CONTROLLER_VERSION,
                ControllerInfo.LEGACY_CONTROLLER_INTERFACE_VERSION,
                false,
                Bundle.EMPTY,
            )
            for (keyCode in listOf(
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            )) {
                val intent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(
                    Intent.EXTRA_KEY_EVENT,
                    KeyEvent(KeyEvent.ACTION_DOWN, keyCode),
                )
                // Returning false lets Media3 dispatch the key through QueueTransport.
                assertFalse("Key $keyCode must not be swallowed", callback.onMediaButtonEvent(session, legacyController, intent))
            }
        } finally {
            session.release()
            library.release()
        }
    }

    @Test fun carCatalogPublishesCustomNowPlayingButtonsAndHandlesCommands() {
        val context = RuntimeEnvironment.getApplication()
        val account = testAccount()
        val library = LibraryPlayer(context, account, rememberQueue = false)
        val catalog = CarCatalog(context, account, library)
        val dummyPlayer = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
        val session = MediaSession.Builder(context, dummyPlayer).setId("auto-custom-test").build()
        try {
            val defaultButtons = catalog.customButtons()
            assertEquals(
                listOf(CarCatalog.CMD_FAVORITE, CarCatalog.CMD_RATE, CarCatalog.CMD_RADIO, CarCatalog.CMD_REPEAT),
                defaultButtons.map { it.sessionCommand?.customAction },
            )
            // Connect an owner so preferences persist CarLayout changes.
            library.connectQueue("car-test-owner")
            library.preferences.setCarLayout(CarLayout(actions = listOf(CarAction.Speed, CarAction.Repeat)))
            assertEquals(
                listOf(CarCatalog.CMD_SPEED, CarCatalog.CMD_REPEAT),
                catalog.customButtons().map { it.sessionCommand?.customAction },
            )
            val selfController = ControllerInfo.createTestOnlyControllerInfo(
                context.packageName, Process.myPid(), Process.myUid(), 1, 1, true, Bundle.EMPTY,
            )
            val repeatResult = catalog.onCustomCommand(
                session, selfController, SessionCommand(CarCatalog.CMD_REPEAT, Bundle.EMPTY), Bundle.EMPTY,
            ).get()
            assertEquals(SessionResult.RESULT_SUCCESS, repeatResult.resultCode)
            assertEquals(Player.REPEAT_MODE_ALL, library.player.repeatMode)

            val speedResult = catalog.onCustomCommand(
                session, selfController, SessionCommand(CarCatalog.CMD_SPEED, Bundle.EMPTY), Bundle.EMPTY,
            ).get()
            assertEquals(SessionResult.RESULT_SUCCESS, speedResult.resultCode)
            assertEquals(1.25f, library.preferences.speed.value, 0.001f)
        } finally {
            catalog.close()
            session.release()
            library.release()
        }
    }

    @Test fun carCatalogFavoriteAndRateCommandsCycleIconsAndLabels() {
        val context = RuntimeEnvironment.getApplication()
        val account = testAccount(offlineOnly = false)
        val library = LibraryPlayer(context, account, rememberQueue = false)
        val catalog = CarCatalog(context, account, library)
        val dummyPlayer = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
        val session = MediaSession.Builder(context, dummyPlayer).setId("auto-feedback-test").build()
        try {
            val song = Track("track-1", "Night Drive", "Mira", "Signals", "record01", 180.0)
            library.play(listOf(song), 0)
            shadowOf(Looper.getMainLooper()).idle()

            val selfController = ControllerInfo.createTestOnlyControllerInfo(
                context.packageName, Process.myPid(), Process.myUid(), 1, 1, true, Bundle.EMPTY,
            )

            // Initial Favorite button is unfilled heart.
            val initialFav = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_FAVORITE }
            assertEquals(R.drawable.oh_heart, initialFav.iconResId)
            assertEquals("Favorite", initialFav.displayName.toString())
            assertTrue(initialFav.isEnabled)

            // Tap Favorite -> filled heart + Unfavorite, tap again -> unfilled heart + Favorite.
            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_FAVORITE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            val favorited = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_FAVORITE }
            assertEquals(R.drawable.oh_heart_filled, favorited.iconResId)
            assertEquals("Unfavorite", favorited.displayName.toString())

            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_FAVORITE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            val unfavorited = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_FAVORITE }
            assertEquals(R.drawable.oh_heart, unfavorited.iconResId)
            assertEquals("Favorite", unfavorited.displayName.toString())

            // Star Rating cycles 0 -> 1 -> 2 -> 3 -> 4 -> 5 -> 0 and accepts explicit EXTRA_STARS.
            val initialRate = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RATE }
            assertEquals(R.drawable.oh_star, initialRate.iconResId)
            assertEquals("Rate song", initialRate.displayName.toString())

            for (expected in 1..5) {
                assertEquals(
                    SessionResult.RESULT_SUCCESS,
                    catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RATE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
                )
                val btn = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RATE }
                assertEquals(R.drawable.oh_star_filled, btn.iconResId)
                assertEquals("Rated ${expected}★", btn.displayName.toString())
            }

            // Wraps from 5 back to 0.
            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RATE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            val wrapped = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RATE }
            assertEquals(R.drawable.oh_star, wrapped.iconResId)
            assertEquals("Rate song", wrapped.displayName.toString())

            // Explicit EXTRA_STARS sets rating directly and clamps to 0..5.
            val explicitArgs = Bundle().apply { putInt(CarCatalog.EXTRA_STARS, 9) }
            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RATE, Bundle.EMPTY), explicitArgs).get().resultCode,
            )
            val clamped = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RATE }
            assertEquals(R.drawable.oh_star_filled, clamped.iconResId)
            assertEquals("Rated 5★", clamped.displayName.toString())
        } finally {
            catalog.close()
            session.release()
            library.release()
        }
    }

    @Test fun carCatalogOfflineRadioTogglesOfflineLocalGuestDjAndRejectsRemoteOnlyFeedback() {
        val context = RuntimeEnvironment.getApplication()
        val offlineAccount = testAccount(offlineOnly = true)
        val libraryWithDownloads = LibraryPlayer(context, offlineAccount, rememberQueue = true)
        val catalog = CarCatalog(context, offlineAccount, libraryWithDownloads)
        val dummyPlayer = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
        val session = MediaSession.Builder(context, dummyPlayer).setId("auto-offline-dj-test").build()
        try {
            val song = Track("track-1", "Night Drive", "Mira", "Signals", "record01", 180.0)
            libraryWithDownloads.play(listOf(song), 0)
            shadowOf(Looper.getMainLooper()).idle()

            val selfController = ControllerInfo.createTestOnlyControllerInfo(
                context.packageName, Process.myPid(), Process.myUid(), 1, 1, true, Bundle.EMPTY,
            )

            val initialRadio = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RADIO }
            assertEquals(R.drawable.oh_radio, initialRadio.iconResId)
            assertEquals("Offline Picks", initialRadio.displayName.toString())
            assertTrue(initialRadio.isEnabled)

            // Tapping radio offline activates GuestDJMode.OfflineLocal.
            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RADIO, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            assertEquals(GuestDJMode.OfflineLocal, libraryWithDownloads.guestDJ.value)
            val activeDj = catalog.customButtons().first { it.sessionCommand?.customAction == CarCatalog.CMD_RADIO }
            assertEquals(R.drawable.oh_disc_3, activeDj.iconResId)
            assertEquals("Offline Picks on", activeDj.displayName.toString())

            // Tapping again turns GuestDJMode.Off.
            assertEquals(
                SessionResult.RESULT_SUCCESS,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RADIO, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            assertEquals(GuestDJMode.Off, libraryWithDownloads.guestDJ.value)

            // Offline track without downloaded feedback store returns invalid state for Favorite/Rate.
            assertEquals(
                SessionResult.RESULT_ERROR_INVALID_STATE,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_FAVORITE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
            assertEquals(
                SessionResult.RESULT_ERROR_INVALID_STATE,
                catalog.onCustomCommand(session, selfController, SessionCommand(CarCatalog.CMD_RATE, Bundle.EMPTY), Bundle.EMPTY).get().resultCode,
            )
        } finally {
            catalog.close()
            session.release()
            libraryWithDownloads.release()
        }
    }
}
