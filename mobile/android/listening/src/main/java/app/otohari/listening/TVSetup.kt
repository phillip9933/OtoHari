package app.otohari.listening

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.staticCompositionLocalOf
import app.otohari.core.NearbyTV
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address

internal class TVOffer(val address: String) {
    val code = CompletableDeferred<String>()
}

internal interface TVSetup {
    suspend fun receive(context: Context, show: suspend (String) -> Unit, review: suspend (String) -> String)
    suspend fun send(context: Context, tv: NearbyTV, address: String): String
}

internal val LocalTVSetup = staticCompositionLocalOf<TVSetup> {
    object : TVSetup {
        private fun network(context: Context): NearbyTV.Network {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val active = checkNotNull(manager.activeNetwork)
            val caps = checkNotNull(manager.getNetworkCapabilities(active))
            check(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            check(!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
            val local = checkNotNull(manager.getLinkProperties(active)).linkAddresses
                .first { it.address is Inet4Address && it.address.isSiteLocalAddress }
            return checkNotNull(NearbyTV.Network.lan(requireNotNull(local.address.hostAddress), local.prefixLength))
        }

        override suspend fun receive(context: Context, show: suspend (String) -> Unit,
                                     review: suspend (String) -> String) {
            val lan = withContext(Dispatchers.IO) { network(context) }
            lan.receive({ withContext(Dispatchers.Main) { show(it) } },
                { withContext(Dispatchers.Main) { review(it) } })
        }

        override suspend fun send(context: Context, tv: NearbyTV, address: String): String =
            withContext(Dispatchers.IO) { network(context).send(tv, address) }
    }
}
