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

@Composable
internal fun ProxySignIn(client: DroppedNeedle, configured: Boolean, apply: (DroppedNeedle?) -> Unit, cancel: () -> Unit) {
    val language = LocalLanguage.current.active
    // Deliberately exclude both entries from Android's saved activity state.
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    BackHandler { cancel() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Heading(language[InterfaceLabel.ProxyAuth])
        Text(client.serverAddress, color = lime)
        Text(language[InterfaceLabel.ProxyHelp], color = muted)
        OutlinedTextField(id, { id = it; invalid = false }, singleLine = true,
            label = { Text(language[InterfaceLabel.ClientId]) }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        OutlinedTextField(secret, { secret = it; invalid = false }, singleLine = true,
            label = { Text(language[InterfaceLabel.ClientSecret]) }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (invalid) Text(language[InterfaceLabel.ProxyInvalid], color = MaterialTheme.colorScheme.error)
        Text(language[InterfaceLabel.ProxySaved], color = muted)
        Key(if (configured) language[InterfaceLabel.ReplaceToken] else language[InterfaceLabel.UseToken]) {
            val next = try { client.withProxy(id, secret) } catch (_: IllegalArgumentException) { null }
            if (next == null) invalid = true else apply(next)
        }
        if (configured) Key(language[InterfaceLabel.RemoveToken]) { apply(null) }
        Key(language[InterfaceLabel.Cancel], click = cancel)
    }
}
