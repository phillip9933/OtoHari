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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun PasswordSignIn(server: DroppedNeedle.PasswordOptions, name: String,
                            linked: (DroppedNeedle.Session) -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var method by remember(server) { mutableStateOf(server.choices.first()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { close() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Key(language[InterfaceLabel.Back], click = close)
        Heading(language[InterfaceLabel.PasswordSignIn])
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        Text(server.address, color = muted)
        if (server.choices.size == 1) Text(method.label)
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in server.choices) FilterChip(selected = item == method, border = null, colors = phoneChipColors(), enabled = !busy, onClick = {
                if (item != method) { method = item; password = ""; username = ""; problem = "" }
            }, label = { Text(item.label) })
        }
        OutlinedTextField(username, { username = it }, enabled = !busy, singleLine = true,
            label = { Text(language[InterfaceLabel.Username]) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, enabled = !busy, singleLine = true,
            label = { Text(language[InterfaceLabel.Password]) }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        PrimaryButton(enabled = !busy && username.isNotBlank() && password.isNotEmpty(), onClick = {
            if (busy) return@PrimaryButton
            busy = true
            problem = ""
            val secret = password
            password = ""
            scope.launch {
                try {
                    val account = server.signIn(method, username, secret, name)
                    ensureActive()
                    linked(account)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = (e as? LinkFailure)?.explanation ?: language[InterfaceLabel.SignInFailed] }
                finally { busy = false }
            }
        }) { Text(if (busy) language[InterfaceLabel.SigningIn] else language[InterfaceLabel.SignIn]) }
    }
}
