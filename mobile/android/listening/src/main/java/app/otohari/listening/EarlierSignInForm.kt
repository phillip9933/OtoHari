package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.DroppedNeedle
import app.otohari.core.EarlierSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private enum class Reconnect { Checking, Offline, Failed }

@Composable
internal fun EarlierSignInForm(
    foreground: Boolean, read: (String) -> String?, offlineOnly: (EarlierSignIn) -> Boolean,
    verify: suspend (EarlierSignIn) -> DroppedNeedle.Session,
    linked: (DroppedNeedle.Session) -> Unit, manual: () -> Unit
) {
    var state by remember { mutableStateOf(Reconnect.Checking) }
    var approvedKey by remember { mutableStateOf<String?>(null) }
    var offlineKey by remember { mutableStateOf<String?>(null) }
    var server by remember { mutableStateOf("") }
    var cancelled by remember { mutableStateOf(false) }
    fun skip() { cancelled = true; manual() }
    BackHandler { skip() }
    LaunchedEffect(foreground, state, cancelled) {
        if (!foreground || cancelled || state != Reconnect.Checking) return@LaunchedEffect
        val prior = try { withContext(Dispatchers.IO) { EarlierSignIn.review(read) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        if (cancelled) return@LaunchedEffect
        if (prior == null) {
            manual()
            return@LaunchedEffect
        }
        server = prior.address
        offlineKey = prior.offlineKey
        try {
            if (approvedKey != offlineKey) {
                val offline = withContext(Dispatchers.IO) {
                    try { offlineOnly(prior) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { true }
                }
                if (offline) {
                    state = Reconnect.Offline
                    return@LaunchedEffect
                }
            }
            val account = withContext(Dispatchers.IO) { verify(prior) }
            ensureActive()
            if (!cancelled) linked(account)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { state = Reconnect.Failed }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Heading("OtoHari")
            if (state == Reconnect.Checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (server.isNotEmpty()) Text("Reconnecting…")
            } else {
                Text(if (state == Reconnect.Offline) "Go online to reconnect to your library?"
                    else "Couldn’t reconnect. Check your connection or sign in again.")
                Text(server, color = muted)
                PrimaryButton(onClick = {
                    if (state == Reconnect.Offline) approvedKey = offlineKey
                    state = Reconnect.Checking
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state == Reconnect.Offline) "Go online" else "Retry")
                }
            }
            if (server.isNotEmpty()) {
                SecondaryButton(onClick = ::skip, modifier = Modifier.fillMaxWidth()) { Text("Sign in another way") }
            }
        }
    }
}
