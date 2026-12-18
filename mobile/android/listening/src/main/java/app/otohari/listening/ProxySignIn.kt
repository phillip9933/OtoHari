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

@Composable
internal fun ProxySignIn(client: DroppedNeedle, configured: Boolean, apply: (DroppedNeedle?) -> Unit, cancel: () -> Unit) {
    // Deliberately exclude both entries from Android's saved activity state.
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    BackHandler { cancel() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Heading("Proxy authentication")
        Text(client.serverAddress, color = lime)
        Text("For servers using Cloudflare Access service tokens. Only use a token for this server. Browser approval may need a separate login.", color = muted)
        OutlinedTextField(id, { id = it; invalid = false }, singleLine = true,
            label = { Text("Client ID") }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        OutlinedTextField(secret, { secret = it; invalid = false }, singleLine = true,
            label = { Text("Client secret") }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (invalid) Text("Check both values. Spaces and line breaks aren't allowed.", color = MaterialTheme.colorScheme.error)
        Text("Saved securely on this device with your session. Sign out to stop using this token here.", color = muted)
        Key(if (configured) "Replace token" else "Use token") {
            val next = try { client.withProxy(id, secret) } catch (_: IllegalArgumentException) { null }
            if (next == null) invalid = true else apply(next)
        }
        if (configured) Key("Remove token") { apply(null) }
        Key("Cancel", click = cancel)
    }
}
