package app.otohari.listening

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.otohari.core.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Supplied by the phone. No browser dependency or cookie handling on TV. */
fun interface DeviceReviewBrowser {
    fun reviewIntent(page: String, target: String): Intent?
}

private fun dateText(seconds: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    .format(Date(seconds * 1000))
private val LoginDevice.title get() = label.ifBlank { if (kind == "companion") "Companion device" else "DN session" }

@Composable
internal fun AccountAccess(
    session: DroppedNeedle.Session,
    television: Boolean,
    expired: () -> Unit,
    browser: DeviceReviewBrowser? = LocalActivity.current as? DeviceReviewBrowser,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val handoff = LocalHandoff.current
    var showPlayers by remember(session) { mutableStateOf(false) }
    if (showPlayers && handoff != null) {
        HandoffScreen(handoff, television) { showPlayers = false }
        return
    }
    val scope = rememberCoroutineScope()
    var services by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(emptyList<LoginDevice>()) }
    var links by remember { mutableStateOf(emptyList<LinkedService>()) }
    var confirm by remember { mutableStateOf<LoginDevice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var showLink by remember { mutableStateOf(false) }
    val page = session.servicesPage
    val approval by produceState<String?>(null, session, television) {
        if (!television) value = try { session.deviceApprovalPage() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    val nearby = LocalTVSetup.current
    var offer by remember(session) { mutableStateOf<NearbyTV?>(null) }
    var review by remember(session) { mutableStateOf<DeviceConsent?>(null) }
    var webReview by remember(session) { mutableStateOf<String?>(null) }
    fun consent(action: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { message = action() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (e: LinkFailure) { message = e.explanation }
            catch (_: Exception) { message = "Couldn’t confirm the request. Check the other device." }
            finally { busy = false }
        }
    }
    suspend fun reviewCode(target: String): String {
        review = session.reviewDevice(target)
        if (review == null) webReview = target
        return ""
    }
    offer?.let { tv ->
        val server = session.serverQrAddress
        AlertDialog(onDismissRequest = { offer = null }, title = { Text("Send server address to TV?") },
            text = { Text("Share $server with the TV at \u2066${tv.host}\u2069. You’ll approve sign-in separately.") },
            confirmButton = { if (server != null) PrimaryButton(onClick = {
                offer = null
                consent {
                    if (session.offlineOnly) return@consent "Turn off offline mode to set up a TV."
                    message = "Choose Continue on your TV."
                    val target = try { nearby.send(context, tv, server) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        return@consent "Couldn’t finish setup. Check both devices are on the same network or enter the address on TV."
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    reviewCode(target)
                }
            }) { Text("Send address") } },
            dismissButton = { TextButton(onClick = { offer = null }) { Text("Cancel") } })
    }
    review?.let { request ->
        fun respond(approve: Boolean) {
            review = null
            consent {
                session.decideDevice(request, approve)
                if (approve) "Approved. Check the other device." else "Sign-in denied."
            }
        }
        AlertDialog(onDismissRequest = { review = null }, title = { Text("Allow this device to sign in?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(request.app, style = MaterialTheme.typography.titleLarge)
                    request.name?.let { Text(it) }
                    Text(session.serverQrAddress.orEmpty())
                    Text(request.code, style = MaterialTheme.typography.headlineMedium)
                    Text("Only allow access to your account if this code matches the device in front of you.")
                    if (request.replaces) Text("This replaces an existing sign-in.", color = MaterialTheme.colorScheme.error)
                    if (request.atLimit) Text("Sign out another device before approving.", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { if (!request.atLimit) PrimaryButton(onClick = { respond(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { respond(false) }) { Text("Deny") } })
    }
    fun load(target: LoginDevice? = null) {
        if (busy) return
        busy = true
        message = if (target == null) "Loading…" else "Signing out device…"
        devices = emptyList()
        links = emptyList()
        scope.launch {
            try {
                val unsupported = "This server doesn’t offer this list."
                if (services) {
                    val result = session.linkedServices()
                    ensureActive()
                    links = result.orEmpty()
                    message = when {
                        result == null -> unsupported
                        result.isEmpty() -> "No linked services."
                        else -> ""
                    }
                } else {
                    val result = if (target == null) session.loginDevices() else session.revokeDevice(target)
                    ensureActive()
                    devices = result.orEmpty()
                    message = when {
                        result == null -> unsupported
                        target != null -> "Device signed out."
                        else -> ""
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (_: Exception) {
                message = if (target == null) "Couldn’t load the list. Try refreshing."
                          else "Couldn’t confirm sign-out. Refresh to check."
            } finally { busy = false }
        }
    }
    LaunchedEffect(session) { load() }
    val launch = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Closing a browser doesn't tell us whether the user approved anything.
        if (!services && !session.offlineOnly) load()
    }
    fun openApproval(target: String) {
        val pageUrl = approval ?: return
        if (session.offlineOnly || television) return
        val fallback = "Open $pageUrl in your browser and enter the code from your TV."
        try {
            val intent = browser?.reviewIntent(pageUrl, target)
            if (intent == null) message = fallback else launch.launch(intent)
        } catch (_: ActivityNotFoundException) { message = fallback }
        catch (_: SecurityException) { message = fallback }
    }
    webReview?.let { url ->
        AlertDialog(onDismissRequest = { webReview = null }, title = { Text("Review in DroppedNeedle") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(session.serverQrAddress.orEmpty())
                    Text(url.substringAfter("#code="), style = MaterialTheme.typography.headlineMedium)
                    Text("Check that this code matches your TV. Your server needs you to confirm in the browser.")
                }
            },
            confirmButton = { PrimaryButton(onClick = {
                webReview = null
                openApproval(url)
            }) { Text("Continue in browser") } },
            dismissButton = { TextButton(onClick = { webReview = null }) { Text("Cancel") } })
    }
    fun back() { if (showLink) showLink = false else close() }
    BackHandler { back() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!television) {
            SubpageHeader(
                title = "Devices & services",
                backLabel = "Back",
                back = ::back,
                eyebrow = "Account",
                trailing = {
                    if (!busy) {
                        SubpageCircleButton("Refresh", R.drawable.oh_refresh_cw, raised = false) { load() }
                    }
                }
            )
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Key("Back", click = ::back)
            if (!showLink) Key("Refresh") { load() }
        }
        if (showLink) {
            Heading("Connected services")
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                remember(page) { linkQR(page) }?.let {
                    Image(it, "DN profile", Modifier.weight(1f).aspectRatio(1f))
                }
                Column(Modifier.weight(1f)) {
                    Text("Scan or open this page on your phone to manage your services.")
                    Text(page, color = muted)
                }
            }
            return@Column
        }
        if (!television) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Devices", "Services").forEachIndexed { index, label ->
                SegmentedButton(selected = services == (index == 1), enabled = !busy,
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    colors = phoneSegmentColors(),
                    onClick = { if (services != (index == 1)) { services = index == 1; load() } }) { Text(label) }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Devices", !services) { if (!busy && services) { services = false; load() } }
            Key("Services", services) { if (!busy && !services) { services = true; load() } }
        }
        if (!television && busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = muted)
        key(services) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 30.dp)) {
                if (!services && handoff != null) item {
                    PlayerHandoffRow(handoff, television) { showPlayers = true }
                }
                if (!services) approval?.let { url ->
                    item {
                        AccountSectionCard {
                            Text("Connect a TV", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Match the code on your TV before allowing access.", color = muted, style = MaterialTheme.typography.bodyMedium)
                            if (!busy) ScanQrButton("Scan TV QR code") { text ->
                                val target = ServerQr.approval(text, url)
                                val tv = NearbyTV.parse(text)
                                when {
                                    tv != null && session.serverQrAddress != null -> offer = tv
                                    target != null -> consent { reviewCode(target) }
                                    else -> message = "Scan the TV approval QR for this DroppedNeedle server."
                                }
                            }
                            SecondaryButton(onClick = { openApproval(url) }, enabled = !busy) { Text("Enter code in browser") }
                        }
                    }
                }
                val automation = context.applicationContext as? TaskerHost
                if (services && !television && automation != null) item {
                    AutomationSettings(automation)
                }
                if (services) item {
                    val manage: () -> Unit = {
                        if (television) showLink = true
                        else try { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
                        catch (_: ActivityNotFoundException) { message = "Open this page in a browser · " + page }
                    }
                    if (television) Key("Manage services on DN", click = manage)
                    else {
                        AccountSectionCard {
                            Text("Manage connections on DroppedNeedle. Changes apply across devices.", color = muted,
                                style = MaterialTheme.typography.bodyMedium)
                            SecondaryButton(onClick = manage) {
                                Text("Manage services on DN")
                                Spacer(Modifier.width(8.dp))
                                Icon(painterResource(R.drawable.oh_external_link), null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
                if (!television && devices.isNotEmpty()) item {
                    Text(
                        "Signed-in devices",
                        Modifier.padding(top = 4.dp).semantics { heading() },
                        color = lettering,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                items(links) { link ->
                    if (!television) AccountSectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(link.service, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text(if (link.enabled) "Enabled" else "Disabled", color = if (link.enabled) lime else muted,
                                style = MaterialTheme.typography.labelLarge)
                        }
                        if (link.username.isNotBlank()) Text(link.username, color = muted)
                    } else RequestRow(true) {
                        Text(link.service + if (link.enabled) " · Enabled" else " · Disabled")
                        if (link.username.isNotBlank()) Text(link.username, color = muted)
                    }
                }
                items(devices) { device ->
                    if (!television) AccountSectionCard {
                        if (device.current) Text("This device", color = lime, style = MaterialTheme.typography.labelLarge)
                        Text(device.title, style = MaterialTheme.typography.titleMedium)
                        Text("Last used · " + dateText(device.lastSeenAt), color = muted, style = MaterialTheme.typography.bodyMedium)
                        Text("Expires · " + dateText(device.expiresAt), color = muted, style = MaterialTheme.typography.bodyMedium)
                        if (device.canRevoke) TextButton(onClick = { confirm = device }, enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Icon(painterResource(R.drawable.oh_log_out), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sign out device")
                        }
                    } else RequestRow(!device.canRevoke) {
                        if (device.current) Text("This device", color = lime)
                        Text(device.title, maxLines = 3)
                        Text("Last used · " + dateText(device.lastSeenAt), color = muted)
                        Text("Expires · " + dateText(device.expiresAt), color = muted)
                        if (device.canRevoke) Key("Sign out device") { confirm = device }
                    }
                }
            }
        }
    }
    confirm?.let { target ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Sign out this device?") },
            text = { Text(target.title + "\nSigned in · " + dateText(target.createdAt), maxLines = 6) },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { confirm = null; load(target) }) { Text("Sign out device") } })
    }
}

@Composable
internal fun AutomationSettings(host: TaskerHost) {
    var enabled by remember(host) { mutableStateOf(host.taskerEnabled) }
    var confirm by remember(host) { mutableStateOf(false) }
    fun change(value: Boolean) {
        host.taskerEnabled = value
        enabled = host.taskerEnabled
        confirm = false
    }
    AccountSectionCard {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(enabled, role = Role.Switch) { if (it) confirm = true else change(false) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Tasker automation", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            ListeningSwitch(enabled, null)
        }
        Text("Allow apps on this phone to control playback and receive song details.",
            style = MaterialTheme.typography.bodyMedium, color = muted)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Allow automation on this phone?") },
        text = { Text("Any app on this phone can send playback commands, change music EQ, favorites and ratings, and receive your listening activity. Only enable this if you trust your installed apps.") },
        confirmButton = { PrimaryButton(onClick = { change(true) }) { Text("Allow automation") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
private fun AccountSectionCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .phonePanel(panel, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}
