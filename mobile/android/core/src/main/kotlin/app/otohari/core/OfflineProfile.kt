package app.otohari.core

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class EarlierPlaybackOwner internal constructor(val key: String, val server: String, val user: String)

data class ListenerProfile(val key: String, val offline: Boolean)

/** The caller provides only the profile associated with the current remembered credential.
 * Never substitute cached data for an HTTP rejection, malformed reply or cancellation. */
suspend fun resolveProfile(fetch: suspend () -> String, cached: () -> String?): ListenerProfile = try {
    ListenerProfile(fetch(), offline = false)
} catch (failure: java.io.IOException) {
    if (failure !is ConnectException && failure !is NoRouteToHostException &&
        failure !is SocketTimeoutException && failure !is UnknownHostException) throw failure
    val key = cached()?.takeIf { it.matches(Regex("pins[.]v1[.][0-9a-f]{64}")) } ?: throw failure
    ListenerProfile(key, offline = true)
}
