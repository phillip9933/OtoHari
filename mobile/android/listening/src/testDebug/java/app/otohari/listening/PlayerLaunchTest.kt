package app.otohari.listening

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerLaunchTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun mediaCardIsDistinctFromOrdinaryPlayerAndCarriesNoRoute() {
        val ordinary = PlayerLaunch.intent(app)
        val card = PlayerLaunch.mediaIntent(app)
        assertNotEquals(ordinary, card)
        val player = shadowOf(ordinary).savedIntent
        val media = shadowOf(card).savedIntent
        assertTrue(PlayerLaunch.requested(app, player))
        assertFalse(PlayerLaunch.mediaRequested(app, player))
        assertFalse(PlayerLaunch.requested(app, media))
        assertTrue(PlayerLaunch.mediaRequested(app, media))
        assertEquals(ComponentName(app.packageName, app.packageName + ".NowPlaying"), media.component)
        assertNull(media.data)
        assertNull(media.extras)
        assertFalse(PlayerLaunch.mediaRequested(app, Intent(media).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertFalse(PlayerLaunch.mediaRequested(app, Intent(media).setClassName(app, "MainActivity")))
        assertFalse(PlayerLaunch.mediaRequested(app, Intent(media).setData(Uri.parse("content://unused"))))
    }

    @Test fun onlyAnActiveRemoteQueueOpensOutputWhenTappingTheMediaCard() {
        assertTrue(PlayerLaunch.showOutput(fromMedia = true, connected = true, preview = false))
        assertFalse(PlayerLaunch.showOutput(fromMedia = false, connected = true, preview = false))
        assertFalse(PlayerLaunch.showOutput(fromMedia = true, connected = false, preview = false))
        assertFalse(PlayerLaunch.showOutput(fromMedia = true, connected = true, preview = true))
    }
}
