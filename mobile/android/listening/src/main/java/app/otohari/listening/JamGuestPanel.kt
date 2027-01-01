package app.otohari.listening

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.otohari.core.*
import kotlinx.coroutines.*

// A remote press explicitly reveals an existing code. Creation and rotation
// still require the separate confirmation in the protected host dialog.
@Composable
internal fun TVJamGuestShortcut(session: DroppedNeedle.Session, page: JamPage?, expired: () -> Unit, stage: Boolean = false) {
    if (!LocalTelevision.current || page == null || !session.canManageJamGuests(page)) return
    key(session, page.jam?.id) {
        var open by remember { mutableStateOf(false) }
        var restore by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        val label = "Show guest QR"
        Box(Modifier.focusRequester(focus)) {
            if (stage) CalderaStagePill(label, R.drawable.oh_external_link, false, label) { open = true }
            else Key(label) { open = true }
        }
        if (open) JamGuestPanel(session, page, expired) { open = false; restore = true }
        else if (restore) LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
            restore = false
        }
    }
}

@Composable
internal fun JamGuestPanel(session: DroppedNeedle.Session, page: JamPage, expired: () -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val wide = LocalWindowInfo.current.containerSize.width >= with(LocalDensity.current) { 650.dp.roundToPx() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var door by remember { mutableStateOf<JamDoor?>(null) }
    var confirm by remember { mutableStateOf<DoorChange?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(close)
    fun load(change: DoorChange? = null) {
        if (busy) return
        val expected = door
        busy = true
        confirm = null
        error = false
        door = null
        scope.launch {
            try {
                val response = session.guestDoor(page, change, expected)
                ensureActive()
                if (change == DoorChange.Disable) dismiss() else door = response
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    LaunchedEffect(session) { load() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) dismiss()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(door) {
        if (door?.code != null) { delay(60000); dismiss() }
    }
    val value = door
    val pending = confirm
    fun back() { if (pending == null) dismiss() else confirm = null }
    val title = when (pending) {
            DoorChange.Issue -> if (value?.code == null) "Create guest link?" else "Change guest code?"
            DoorChange.Disable -> "Turn off guest link?"
            else -> "Guest link"
    }
    val television = LocalTelevision.current
    val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    busy -> if (television) CircularProgressIndicator() else Text("Checking guest access…", color = muted)
                    error -> Text("Couldn’t confirm guest access. Reopen the guest link to check it.")
                    pending == DoorChange.Disable -> Text("Removes all guests and their waiting songs. Approved songs stay.")
                    pending == DoorChange.Issue && value?.code != null ->
                        Text("The old code stops working. Clears everyone waiting at the door. Joined guests stay.")
                    pending == DoorChange.Issue -> Text("Anyone with the link and code can search library titles and artists and suggest songs. Guests can’t stream music.")
                    value?.restricted == true -> Text("You don’t have permission to show guest links. You can still turn off an existing link.")
                    value != null -> {
                        if (value.code != null) {
                            if (wide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    GuestQR(value)
                                    Column { GuestCode(value) }
                                }
                            } else {
                                GuestCode(value)
                                Box(Modifier.align(Alignment.CenterHorizontally)) { GuestQR(value) }
                            }
                        } else Text("Guest access is off. Create a link for people without an account.")
                        val action = if (value.code == null) "Create guest link" else "New code"
                        if (value.code == null) JamPlaybackAction(action, R.drawable.oh_external_link) { confirm = DoorChange.Issue }
                        else MenuAction(television, R.drawable.oh_refresh_cw, action) { confirm = DoorChange.Issue }
                    }
                }
                if (pending == null && value != null && (value.code != null || value.restricted)) {
                    TextButton(onClick = { confirm = DoorChange.Disable }) {
                        Text("Turn off guest link", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
    }
    if (!television) {
        JamSheet(title, if (pending == null) "Back" else "Cancel", ::back, busy, secure = true,
            confirm = if (pending != null) "Confirm" else null, destructive = pending == DoorChange.Disable,
            commit = { if (pending != null) load(pending) }, content = content)
        return
    }
    AlertDialog(onDismissRequest = ::back,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = !wide),
        title = { Text(title) }, text = content,
        confirmButton = { if (pending != null) Key("Confirm") { load(pending) } },
        dismissButton = { Key(if (pending == null) "Back" else "Cancel") { back() } })
}

@Composable
private fun GuestQR(value: JamDoor) {
    val image = remember(value) { value.qr?.let(::linkQR) }
    if (image != null) Image(image, "Scan to join the Jam", Modifier.size(176.dp))
    else Text("Can’t display the QR code.")
}

@Composable
private fun GuestCode(value: JamDoor) {
    Text(value.code.orEmpty(), style = MaterialTheme.typography.headlineLarge, color = lime,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth())
    if (value.waiting) Text(if (LocalTelevision.current) "Guests need your approval in Listeners." else "Approve guests in People.")
    Text("Scan and enter the code to suggest songs. This screen hides after a minute. The link stays on.", color = muted)
}
