package app.otohari.listening

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class PhoneLauncherTest {
    @Test fun olderLauncherDefersUntilStopAndRestoresTheOriginal() {
        val context = RuntimeEnvironment.getApplication()
        fun active() = LauncherColor.entries.single { it.active(context) }
        assertEquals(LauncherColor.Original, active())
        PhoneLauncher.choose(LauncherColor.Ocean)
        PhoneLauncher.choose(LauncherColor.Rose)
        assertEquals(LauncherColor.Original, active())
        PhoneLauncher.onStop(context)
        assertFalse(PhoneLauncher.failed)
        assertNull(PhoneLauncher.pending)
        assertEquals(LauncherColor.Rose, active())
        PhoneLauncher.choose(LauncherColor.Original)
        PhoneLauncher.onStop(context)
        assertEquals(LauncherColor.Original, active())
    }
}
