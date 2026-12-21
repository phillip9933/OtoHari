package app.otohari.listening

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.otohari.core.DeviceReport.Connection
import app.otohari.core.DroppedNeedle
import app.otohari.core.SessionExpired
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private fun connection(context: Context): Connection {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return Connection.Unknown
    val network = manager.activeNetwork ?: return Connection.Offline
    val path = manager.getNetworkCapabilities(network) ?: return Connection.Unknown
    return when {
        path.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Connection.Cellular
        path.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Connection.Wifi
        path.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Connection.Ethernet
        else -> Connection.Other
    }
}

internal fun currentConnection(context: Context): Connection =
    try { connection(context) } catch (_: SecurityException) { Connection.Unknown }

@Composable
internal fun rememberConnection(): Connection {
    val context = LocalContext.current
    var route by remember(context) { mutableStateOf(currentConnection(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                route = currentConnection(context)
            }
            override fun onLost(network: Network) { route = currentConnection(context) }
        }
        val registered = runCatching { manager?.registerDefaultNetworkCallback(observer) }.isSuccess
        onDispose { if (registered) runCatching { manager?.unregisterNetworkCallback(observer) } }
    }
    return route
}

@Composable
internal fun StreamingStatus(session: DroppedNeedle.Session, offline: Boolean, television: Boolean, expired: () -> Unit) {
    if (offline) {
        Text("Offline mode is on. Stream settings apply when you reconnect.", color = muted)
        return
    }
    val route = rememberConnection()
    Text(when (route) {
        Connection.Wifi -> "Connection · Wi-Fi"
        Connection.Ethernet -> "Connection · Ethernet"
        Connection.Cellular -> "Connection · Cellular"
        Connection.Offline -> "Connection · Offline"
        Connection.Other -> "Connection · Other network"
        Connection.Unknown -> "Connection · Unknown"
    }, color = muted)
    var attempt by remember(session) { mutableIntStateOf(0) }
    var conversion by remember(session, attempt) { mutableStateOf("") }
    LaunchedEffect(session, attempt) {
        try {
            val result = session.conversionState()
            coroutineContext.ensureActive()
            conversion = result.ifBlank { "unknown" }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { coroutineContext.ensureActive(); expired() }
        catch (_: Exception) { conversion = "unknown" }
    }
    Text(when (conversion) {
        "on" -> "DN can convert streams for both profiles."
        "off" -> "Conversion is off in DN. Original files will play until conversion is enabled in Connect Apps."
        "unavailable" -> "DN can’t use FFmpeg. Original files can still play."
        "" -> "Checking server conversion…"
        else -> "Couldn’t check server conversion support."
    }, color = muted)
    if (conversion != "" && conversion != "on") {
        if (television) Key("Check conversion again") { attempt++ }
        else TextButton(onClick = { attempt++ }) { Text("Check conversion again") }
    }
}
