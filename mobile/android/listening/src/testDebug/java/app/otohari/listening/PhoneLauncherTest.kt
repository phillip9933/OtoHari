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
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun shortcutUsesChosenColorsWithoutSwitchingLauncherAlias() {
        val context = RuntimeEnvironment.getApplication()
        val image = HomeIcon.render(context, 0x112244, 0xefa4c1)
        assertEquals(0xffefa4c1.toInt(), image.getPixel(0, 0))
        assertTrue((110..320).any { image.getPixel(it, 216) == 0xff112244.toInt() })
        assertTrue(LauncherColor.Original.active(context))
    }

    @Test fun followsOnlyTheBasePaletteAndRemembersCustom() {
        val context = RuntimeEnvironment.getApplication()
        val ocean = app.otohari.core.DeviceTheme(app.otohari.core.ThemePreset.Ocean).phonePalette(true)
        val system = app.otohari.core.DeviceTheme(app.otohari.core.ThemePreset.System)
        PhoneLauncher.set(context, IconMode.Follow, LauncherColor.Iris, ocean)
        assertEquals(LauncherColor.Ocean, PhoneLauncher.pending)
        PhoneLauncher.sync(context, system.phonePalette(false))
        assertEquals(LauncherColor.Snow, PhoneLauncher.pending)
        PhoneLauncher.sync(context, system.phonePalette(true))
        assertNull(PhoneLauncher.pending)
        PhoneLauncher.set(context, IconMode.Custom, PhoneLauncher.custom(context), ocean)
        PhoneLauncher.sync(context, system.phonePalette(false))
        assertEquals(LauncherColor.Iris, PhoneLauncher.pending)
        PhoneLauncher.set(context, IconMode.Default, LauncherColor.Iris, ocean)
        assertNull(PhoneLauncher.pending)
        assertEquals(LauncherColor.Iris, PhoneLauncher.custom(context))
    }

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
