package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.otohari.core.DroppedNeedle
import app.otohari.core.LinkFailure
import app.otohari.core.signInWithToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun TokenSignIn(server: DroppedNeedle, name: String, keep: Boolean,
                         linked: (DroppedNeedle.Session, Boolean) -> Unit, close: () -> Unit) {
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    BackHandler { close() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Key("Back", click = close)
        Heading("Use a device token")
        Text(server.serverAddress, color = lime)
        Text("Only use a token issued by this server for this phone. Signing out revokes it.", color = muted)
        OutlinedTextField(token, { token = it }, enabled = !busy, singleLine = true,
            label = { Text("Device token") }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        Text(if (keep) "Stay signed in on this device" else "Sign in for this session", color = muted)
        PrimaryButton(enabled = !busy && token.isNotBlank(), onClick = {
            if (busy) return@PrimaryButton
            busy = true
            problem = ""
            val secret = token
            token = ""
            scope.launch {
                try {
                    val account = server.signInWithToken(secret, name)
                    ensureActive()
                    linked(account, keep)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = (e as? LinkFailure)?.explanation ?: "Couldn’t verify the token. Check your connection." }
                finally { busy = false }
            }
        }) { Text(if (busy) "Verifying…" else "Sign in") }
    }
}
