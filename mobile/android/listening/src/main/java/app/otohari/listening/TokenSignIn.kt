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
import app.otohari.core.InterfaceLabel
import app.otohari.core.LinkFailure
import app.otohari.core.signInWithToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun TokenSignIn(server: DroppedNeedle, name: String,
                         linked: (DroppedNeedle.Session) -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    BackHandler { close() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Key(language[InterfaceLabel.Back], click = close)
        Heading(language[InterfaceLabel.UseDeviceToken])
        Text(server.serverAddress, color = lime)
        Text(language[InterfaceLabel.TokenHint], color = muted)
        OutlinedTextField(token, { token = it }, enabled = !busy, singleLine = true,
            label = { Text(language[InterfaceLabel.DeviceToken]) }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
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
                    linked(account)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = (e as? LinkFailure)?.explanation ?: "Couldn’t verify the token. Check your connection." }
                finally { busy = false }
            }
        }) { Text(if (busy) language[InterfaceLabel.VerifyingToken] else language[InterfaceLabel.SignIn]) }
    }
}
