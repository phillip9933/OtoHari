package app.otohari.playback

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import java.net.NoRouteToHostException
import javax.net.ssl.SSLException

/** Network identity matters even when both networks use the same quality. */
internal data class StreamRoute(val network: Any, val wifi: Boolean)

/** Per occurrence. A different transport can select different audio bytes. Only
 * reprepare at media time after a failure, never splice responses or stop a healthy stream. */
internal class StreamRecovery {
    @Volatile var openedOn: StreamRoute? = null
    private var lastAttempt = 0L
    private var attempts = 0
    private var firstFailure: Long? = null

    fun ready() { firstFailure = null }

    // Media3 can deliver the error before Android changes its default network.
    // Start the deadline at the error, not when the replacement route arrives.
    fun begin(position: Long, now: Long): Boolean {
        if (firstFailure == null) firstFailure = now
        if (position - lastAttempt >= 5_000) attempts = 0
        return attempts < 2 && withinDeadline(now)
    }

    fun withinDeadline(now: Long) = firstFailure?.let { now - it in 0L until 120_000L } == true

    /** Observe only while this exact transport error still owns the player. */
    class Watch(private val original: StreamRoute?) {
        private var offline = false

        fun changed(route: StreamRoute?): Boolean {
            if (route == null) offline = true
            return offline || route != original
        }
    }

    fun attempted(position: Long) {
        lastAttempt = position
        attempts++
    }

    companion object {
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun transportError(code: Int, error: Throwable?): Boolean {
            var transport = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            if (!transport && code != PlaybackException.ERROR_CODE_IO_UNSPECIFIED) return false
            var cause = error
            repeat(10) {
                val problem = cause ?: return transport
                when (problem) {
                    is SSLException, is HttpDataSource.InvalidResponseCodeException -> return false
                    is NoRouteToHostException -> transport = true
                }
                cause = problem.cause
            }
            return false
        }
    }
}
