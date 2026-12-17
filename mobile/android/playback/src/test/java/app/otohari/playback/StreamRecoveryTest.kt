package app.otohari.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.NoRouteToHostException
import javax.net.ssl.SSLException

class StreamRecoveryTest {
    private val wifi = StreamRoute(1, true)
    private val mobile = StreamRoute(1, false)

    @Test fun removingADownloadCannotSwitchASeekToTheNetwork() {
        val saved = app.otohari.core.SavedTrack(app.otohari.core.Track("id", "Song", "", "", ""),
            java.io.File("music/audio"), 100000)
        checkDownloadBinding(null, null)
        checkDownloadBinding(null, saved)
        checkDownloadBinding(saved, saved.copy(cached = true))
        assertThrows(IOException::class.java) { checkDownloadBinding(saved, null) }
        assertThrows(IOException::class.java) { checkDownloadBinding(saved, saved.copy(bytes = 99000)) }
        assertThrows(IOException::class.java) { checkDownloadBinding(saved, saved.copy(file = java.io.File("other"))) }
    }

    @Test fun noReplayOnSamePathOrStaleReconnect() {
        val recovery = StreamRecovery()
        recovery.openedOn = wifi
        val watch = StreamRecovery.Watch(recovery.openedOn)
        assertTrue(recovery.begin(3000, 100))
        assertFalse(watch.changed(wifi.copy()))
        assertTrue(watch.changed(mobile))
        assertFalse(watch.changed(wifi.copy()))
        assertTrue(watch.changed(StreamRoute(2, true)))
        assertTrue(recovery.withinDeadline(120099))
        assertFalse(recovery.withinDeadline(120100))
        assertFalse(recovery.begin(3000, 120101))
        recovery.ready()
        assertTrue(recovery.begin(3000, 120102))
    }

    @Test fun lostRouteCanReturnWithSameIdentityOnlyForThatOutage() {
        val watch = StreamRecovery.Watch(wifi)
        assertFalse(watch.changed(wifi))
        assertTrue(watch.changed(null))
        assertTrue(watch.changed(wifi))
        assertFalse(StreamRecovery.Watch(wifi).changed(wifi))
    }

    @Test fun limitFlappingUntilPlaybackAdvances() {
        val recovery = StreamRecovery()
        recovery.openedOn = wifi
        assertTrue(recovery.begin(100, 100))
        recovery.attempted(100)
        recovery.openedOn = mobile
        assertTrue(recovery.begin(200, 1500))
        recovery.attempted(200)
        recovery.openedOn = wifi
        recovery.ready()
        assertFalse(recovery.begin(200, 3000))
        assertTrue(recovery.begin(5200, 9000))
    }

    @Test fun refuseBadStatusCertificatesAndDecoderFailures() {
        val network = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertTrue(StreamRecovery.transportError(network, IOException()))
        assertTrue(StreamRecovery.transportError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException(NoRouteToHostException())))
        assertFalse(StreamRecovery.transportError(network, IOException(SSLException("invalid"))))
        assertFalse(StreamRecovery.transportError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, IOException()))
        assertFalse(StreamRecovery.transportError(PlaybackException.ERROR_CODE_DECODING_FAILED, null))
    }
}
