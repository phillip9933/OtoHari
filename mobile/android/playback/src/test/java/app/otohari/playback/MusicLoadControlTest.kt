package app.otohari.playback

import androidx.media3.exoplayer.DefaultLoadControl
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicLoadControlTest {
    @Test fun smallHeapsAndLowRamKeepMedia3BudgetAndLargeHeapsAreBounded() {
        val mib = 1024 * 1024
        assertEquals(DefaultLoadControl.DEFAULT_AUDIO_BUFFER_SIZE, MusicLoadControl.budget(64L * mib, false))
        assertEquals(DefaultLoadControl.DEFAULT_AUDIO_BUFFER_SIZE, MusicLoadControl.budget(512L * mib, true))
        assertEquals(32 * mib, MusicLoadControl.budget(256L * mib, false))
        assertEquals(48 * mib, MusicLoadControl.budget(512L * mib, false))
        assertEquals(48 * mib, MusicLoadControl.budget(Long.MAX_VALUE, false))
    }
}
