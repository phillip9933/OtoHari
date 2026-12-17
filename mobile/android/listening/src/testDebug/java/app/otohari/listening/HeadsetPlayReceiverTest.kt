package app.otohari.listening

import android.content.Intent
import android.os.UserManager
import android.view.KeyEvent
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeadsetPlayReceiverTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun press(code: Int, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0, flags: Int = 0): Intent? {
        val key = KeyEvent(1, 1, action, code, repeat, 0, 0, 0, flags)
        val source = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, key)
            .putExtra("uri", "https://untrusted.invalid/").setData(android.net.Uri.parse("content://unused"))
        HeadsetPlayReceiver().onReceive(app, source)
        return shadowOf(app).nextStartedService
    }

    @Test fun requiresAFirstPressAndAnUnlockedDeviceAndDropsAllCallerData() {
        val users = shadowOf(app.getSystemService(UserManager::class.java))
        users.setUserUnlocked(true)
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        File(app.noBackupFilesDir, "session.v1").writeText("Unreadable")
        users.setUserUnlocked(false)
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        users.setUserUnlocked(true)
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY, action = KeyEvent.ACTION_UP))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY, repeat = 1))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY, flags = KeyEvent.FLAG_CANCELED))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PAUSE))
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)) {
            val request = checkNotNull(press(code))
            assertEquals(PlaybackService::class.java.name, request.component!!.className)
            assertEquals(HeadsetPlayReceiver.RESUME, request.action)
            assertEquals(setOf(HeadsetPlayReceiver.GENERATION), request.extras!!.keySet())
            assertNull(request.data)
        }
    }

    @Test fun lateMediaNotificationStartDoesNotWakeAReplacementService() {
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val host = service.get()
            host.onStartCommand(Intent(host, PlaybackService::class.java), 0, 47)
            assertNull(host.account)
            assertTrue(shadowOf(host).isForegroundStopped)
            assertEquals(47, shadowOf(host).stopSelfResultId)
        } finally { service.destroy() }
    }

    @Test fun stoppedOrSignedOutPhoneDoesNotBecomeAnIdleForegroundService() {
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        File(app.noBackupFilesDir, "session.v1").writeText("Unreadable")
        val request = checkNotNull(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_STOP))
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val host = service.get()
            host.onStartCommand(request, 0, 42)
            assertNull(host.account)
            assertTrue(shadowOf(host).isForegroundStopped)
            assertEquals(42, shadowOf(host).stopSelfResultId)
        } finally { service.destroy() }
    }
}
