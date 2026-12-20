package app.otohari.listening

import android.content.Intent
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import android.os.Bundle
import android.os.Looper
import android.os.Process
import app.otohari.core.CarAction
import app.otohari.core.CarLayout
import app.otohari.core.DroppedNeedle
import app.otohari.playback.LibraryPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoMediaButtonTest {
    @Test fun steeringWheelLegacyMediaButtonIsNotSwallowedWhenUntrusted() {
        val context = RuntimeEnvironment.getApplication()
        val account = DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(),
            "test",
        )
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
        val account = DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(),
            "test",
        )
        val library = LibraryPlayer(context, account, rememberQueue = false)
        val catalog = CarCatalog(context, account, library)
        val dummyPlayer = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
        val session = MediaSession.Builder(context, dummyPlayer).setId("auto-custom-test").build()
        try {
            val defaultButtons = catalog.customButtons()
            assertEquals(
                listOf(CarCatalog.CMD_FAVORITE, CarCatalog.CMD_SHUFFLE, CarCatalog.CMD_REPEAT, CarCatalog.CMD_RADIO),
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
}
