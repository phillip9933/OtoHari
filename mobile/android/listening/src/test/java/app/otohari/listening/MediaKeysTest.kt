package app.otohari.listening

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class MediaKeysTest {
    @Test fun arrowsStayWithFocusAndStopKeepsTheQueue() {
        assertNull(MediaPress.resolve(KeyEvent.KEYCODE_DPAD_LEFT, true, 0))
        assertNull(MediaPress.resolve(KeyEvent.KEYCODE_BACK, false, 0))
        assertEquals(MediaPress.Pause, MediaPress.resolve(KeyEvent.KEYCODE_MEDIA_STOP, true, 0))
        assertEquals(MediaPress.Consume, MediaPress.resolve(KeyEvent.KEYCODE_MEDIA_STOP, false, 0))
    }

    @Test fun repeatIsLimitedToSeek() {
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            for (repeat in 1..20) assertEquals(MediaPress.Consume, MediaPress.resolve(code, true, repeat))
        }
        for ((key, press) in listOf(KeyEvent.KEYCODE_MEDIA_REWIND to MediaPress.Rewind,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to MediaPress.Forward)) {
            assertEquals(press, MediaPress.resolve(key, true, 0))
            assertEquals(MediaPress.Consume, MediaPress.resolve(key, true, 1))
            assertEquals(press, MediaPress.resolve(key, true, 4))
            assertEquals(MediaPress.Consume, MediaPress.resolve(key, false, 4))
        }
    }
}
