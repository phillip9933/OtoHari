package app.otohari.listening

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import app.otohari.core.*
import app.otohari.core.DroppedNeedle.PhoneMethod
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun PairAction(label: String, television: Boolean, primary: Boolean = false, click: () -> Unit) {
    if (television) return Key(label, click = click)
    PrimaryButton(
        onClick = click,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.medium,
        colors = if (primary) ButtonDefaults.buttonColors(actionFill, actionInk) else ButtonDefaults.buttonColors(phoneRaised, lettering)
    ) {
        Text(label, modifier = if (primary) Modifier else Modifier.fillMaxWidth(),
            fontSize = 16.sp, fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal)
    }
}

private enum class CredentialForm { Password, Token }

private enum class PairStep { Idle, Checking, ConfirmMethod, Browser, Waiting }

@Composable
private fun StaySignedIn(keep: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(keep, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Stay signed in on this device", color = muted, modifier = Modifier.weight(1f))
        ListeningSwitch(checked = keep, onCheckedChange = null)
    }
}

@Composable
internal fun PairDevice(name: String, television: Boolean, clientID: String,
                        openBrowser: suspend (String) -> String?,
                        clientFor: (String, String) -> DroppedNeedle = ::DroppedNeedle,
                        pendingPages: List<String> = emptyList(),
                        retrySignOut: () -> Unit = {},
                        foreground: Boolean = true,
                        linked: (DroppedNeedle.Session, Boolean) -> Unit) {
    var keep by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf(if (television) "https://" else "") }
    var proxy by remember(server, clientID) { mutableStateOf<DroppedNeedle?>(null) }
    var editProxy by remember { mutableStateOf(false) }
    val base = remember(server, clientID) { runCatching { clientFor(server, clientID) }.getOrNull() }
    val client = proxy ?: base
    if (editProxy && base != null) {
        ProxySignIn(base, proxy != null, { proxy = it; editProxy = false }, { editProxy = false })
        return
    }
    var method by remember(client) { mutableStateOf<DroppedNeedle.Pairing?>(null) }
    var step by remember { mutableStateOf(PairStep.Idle) }
    var advanced by remember { mutableStateOf(false) }
    var more by remember(method) { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var credentials by remember(client) { mutableStateOf<CredentialForm?>(null) }
    if (client != null && !television) when (credentials) {
        CredentialForm.Password -> return PasswordSignIn(checkNotNull(method?.passwords), name, keep, linked) { credentials = null }
        CredentialForm.Token -> return TokenSignIn(client, name, keep, linked) { credentials = null }
        null -> Unit
    }
    var approval by remember { mutableStateOf<Approval?>(null) }
    var phoneOffer by remember { mutableStateOf<TVOffer?>(null) }
    fun cancel() {
        phoneOffer?.code?.cancel()
        phoneOffer = null
        step = PairStep.Idle
        approval = null
        method = null
    }
    var retry by remember { mutableStateOf(false) }
    var showCheck by remember(server) { mutableStateOf(false) }
    if (showCheck && client != null) {
        CheckCodeSignIn(client, television) {
            // Do fresh discovery on Continue after an admin changes the registration.
            cancel()
            retry = true
            error = ""
            showCheck = false
        }
        return
    }
    val context = LocalContext.current
    val nearby = LocalTVSetup.current
    var setupQR by remember { mutableStateOf<String?>(null) }
    var setupEnded by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val emptyTV = step == PairStep.Idle && server == "https://" && !advanced && pendingPages.isEmpty()
    val listening = television && foreground && (emptyTV || phoneOffer != null)
    LaunchedEffect(listening, attempt) {
        setupQR = null
        setupEnded = false
        if (!listening) {
            phoneOffer?.code?.cancel()
            phoneOffer = null
            return@LaunchedEffect
        }
        try {
            nearby.receive(context, { setupQR = it }) { address ->
                setupQR = null
                val offer = TVOffer(address)
                phoneOffer = offer
                kotlinx.coroutines.withTimeoutOrNull(65_000) { offer.code.await() }
                    ?: throw java.io.IOException("Confirmation expired")
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep manual sign-in available. */ }
        finally {
            // A late cancellation from the previous attempt must not clear a new QR.
            if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true) {
                setupQR = null
                phoneOffer = null
                setupEnded = true
            }
        }
    }
    if (step == PairStep.Idle && foreground) phoneOffer?.let { offer ->
        val stop = {
            offer.code.cancel()
            phoneOffer = null
            attempt++
            Unit
        }
        AlertDialog(onDismissRequest = stop, title = { Text("Connect to this server?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(offer.address + "\n\nContinue only if you sent this address from your phone.")
                    Key("Stay signed in on this TV · " + if (keep) "On" else "Off", keep) { keep = !keep }
                }
            },
            confirmButton = { PrimaryButton(onClick = {
                if (foreground && offer === phoneOffer && offer.code.isActive) {
                    server = offer.address
                    proxy = null
                    error = ""
                    retry = true
                    step = PairStep.Checking
                }
            }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = stop) { Text("Cancel") } })
    }
    BackHandler(step != PairStep.Idle) { cancel() }
    LaunchedEffect(step) {
        try {
            when (step) {
                PairStep.Checking -> {
                    val choice = checkNotNull(client).pairing(allowBrowser = !television)
                    ensureActive()
                    if (step != PairStep.Checking) return@LaunchedEffect
                    if (choice.usesPlex) phoneOffer?.code?.cancel()
                    method = choice
                    step = if (!television || choice.usesPlex) PairStep.ConfirmMethod else PairStep.Waiting
                }
                PairStep.Browser -> {
                    val choice = checkNotNull(method)
                    val account = choice.browser(name, openBrowser)
                    ensureActive()
                    if (method === choice && step == PairStep.Browser) linked(account, keep)
                }
                PairStep.Waiting -> {
                    val choice = checkNotNull(method)
                    val account = choice.start(name) {
                        if (method === choice) {
                            approval = it
                            phoneOffer?.code?.complete(it.code)
                        }
                    }
                    ensureActive()
                    if (method === choice) linked(account, keep)
                }
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (step == PairStep.Idle) return@LaunchedEffect
            error = (e as? LinkFailure)?.explanation ?: "Check your DN HTTPS address and app registration."
            cancel()
        }
    }
    val addressFocus = remember { FocusRequester() }
    fun withServer(action: () -> Unit) {
        if (base == null) {
            error = "Enter your DN HTTPS address."
            addressFocus.requestFocus()
            return
        }
        error = ""
        action()
    }
    val proceedFocus = remember { FocusRequester() }
    val actionFocus = remember { FocusRequester() }
    // Keep a remote user on an actionable control when the keyboard or code disappears.
    if (television) LaunchedEffect(step) {
        withFrameNanos { }
        when (step) {
            PairStep.Idle -> if (retry && client != null) proceedFocus.requestFocus() else addressFocus.requestFocus()
            else -> actionFocus.requestFocus()
        }
    }
    Row(Modifier.fillMaxSize(), verticalAlignment = if (television) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.Center) {
        val form = if (television) Modifier.weight(1f) else Modifier.widthIn(max = 500.dp).fillMaxWidth()
        Column(form.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (television) {
                Text("OtoHari", color = lime, fontSize = 30.sp, fontWeight = FontWeight.Black)
                if (step == PairStep.Idle) Text("Connect to DroppedNeedle", color = lettering, fontSize = 24.sp)
                Text(name, color = muted)
            } else {
                Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(54.dp, 34.dp), tint = lime)
                if (step == PairStep.Idle) {
                    Text("Connect your server", Modifier.padding(top = 54.dp), color = lime,
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text("OtoHari is an unofficial music player for DroppedNeedle.", color = muted)
                }
            }
            if (step == PairStep.Idle) {
                OutlinedTextField(server, { server = it; error = "" }, singleLine = true,
                    placeholder = { if (!television) Text("https://music.example.com") },
                    label = { Text("Server address") }, modifier = Modifier.fillMaxWidth().focusRequester(addressFocus),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = if (television) KeyboardActions(onDone = { proceedFocus.requestFocus() })
                        else KeyboardActions(onDone = { withServer { step = PairStep.Checking } }))
                if (error.isNotEmpty()) Text(error, color = warning)
                if (television) {
                    Key("Stay signed in · " + if (keep) "On" else "Off", keep) { keep = !keep }
                }
                Box(Modifier.focusRequester(proceedFocus)) {
                    PairAction("Continue", television, primary = true) {
                        withServer { retry = true; step = PairStep.Checking }
                    }
                }
                if (!television) ScanQrButton("Scan server QR code") { text ->
                    val address = ServerQr.address(text)
                    if (address == null) error = "Scan the HTTPS server address. Approve a TV from Devices or your phone’s camera."
                    else {
                        server = address
                        proxy = null
                        advanced = false
                        error = ""
                    }
                }
                if (television || client != null) {
                    val label = if (advanced) "Hide advanced settings" else if (proxy != null) "Advanced settings · Proxy on" else "Advanced settings"
                    if (television) Key(label) { advanced = !advanced }
                    else TextButton(onClick = { advanced = !advanced }) { Text(label) }
                    if (advanced) {
                        PairAction(if (proxy == null) "Proxy authentication" else "Proxy authentication · On", television) {
                            withServer { editProxy = true }
                        }
                        if (client != null) PairAction("Check code sign-in", television) { showCheck = true }
                        if (!television && error.isNotEmpty()) {
                            StaySignedIn(keep) { keep = it }
                            PairAction("Use a device token", false) { withServer { credentials = CredentialForm.Token } }
                        }
                    }
                }
                if (!television) PlayPrivacyLinks()
                if (pendingPages.isNotEmpty()) {
                    Text("Signed out here. OtoHari will retry server sign-out while the app is open.", color = muted)
                    for (page in pendingPages) {
                        Text(page.removeSuffix("/profile#sessions"), color = muted)
                        if (!television) Key("Manage server sessions") {
                            try { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
                            catch (_: Exception) { error = "Open Profile → Sessions in DroppedNeedle." }
                        }
                    }
                    if (television) Text("To sign out manually, open Profile → Sessions in DroppedNeedle.", color = muted)
                    Key("Retry server sign-out") {
                        if (television) addressFocus.requestFocus()
                        retrySignOut()
                    }
                }
            } else {
                val link = approval
                if (step == PairStep.ConfirmMethod) {
                    val choice = checkNotNull(method)
                    Text(if (television) "Sign in with Plex" else "Sign in to DroppedNeedle", fontSize = 22.sp)
                    Text(choice.address, color = lime)
                    if (television) {
                        Text("Only approve sign-in if you recognize this server.", color = muted)
                        Box(Modifier.focusRequester(actionFocus)) {
                            Key("Continue with Plex") { step = PairStep.Waiting }
                        }
                    } else {
                        StaySignedIn(keep) { keep = it }
                        val options = choice.phoneMethods
                        for ((index, option) in options.withIndex()) {
                            if (index > 0 && !more) break
                            val label = when (option) {
                                PhoneMethod.Code -> "Sign in with a code"
                                PhoneMethod.Browser -> "Continue in browser"
                                PhoneMethod.Plex -> "Continue with Plex"
                                PhoneMethod.Password -> if (choice.passwords?.choices == listOf(DroppedNeedle.PasswordMethod.Jellyfin))
                                    "Sign in with Jellyfin" else "Use a password"
                            }
                            if (option == PhoneMethod.Code) {
                                Text(if (choice.codeSupportsSso) "You can use SSO in your browser, then approve this device."
                                    else "Sign in through your browser and approve this device.", color = muted)
                            }
                            PairAction(label, false, primary = index == 0) {
                                when (option) {
                                    PhoneMethod.Code -> step = PairStep.Waiting
                                    PhoneMethod.Browser -> step = PairStep.Browser
                                    PhoneMethod.Plex -> { method = choice.explicitPlex(); step = PairStep.Waiting }
                                    PhoneMethod.Password -> credentials = CredentialForm.Password
                                }
                            }
                            if (index == 0) TextButton(onClick = { more = !more }) {
                                Text(if (more) "Hide other sign-in methods" else "Other sign-in methods")
                            }
                        }
                        if (options.isEmpty()) Text("No sign-in methods are enabled. You can still use a device token.", color = muted)
                        if (more || options.isEmpty()) PairAction("Use a device token", false) { credentials = CredentialForm.Token }
                    }
                } else if (step == PairStep.Browser) {
                    Text("Waiting for browser sign-in…", color = lime)
                } else if (link == null) Text("Contacting your server…", color = muted)
                else if (method?.usesPlex == true) {
                    Text(if (television) "Scan with your phone to approve DroppedNeedle at app.plex.tv."
                        else "Approve DroppedNeedle at app.plex.tv, then return here.")
                    Text(link.address, color = muted)
                    Text("Waiting for Plex approval…", color = lime)
                } else {
                    Text(if (television) "On your phone, open OtoHari → Settings → Devices & services → Scan TV QR code. Or enter the code at" else "Confirm the code in your browser",
                        color = muted)
                    Text(link.address, color = muted)
                    Text(link.code, color = lime, fontSize = 38.sp, fontWeight = FontWeight.Bold)
                }
                if (!television && link != null) Key("Open browser") {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, link.qr.toUri())) }
                    catch (_: android.content.ActivityNotFoundException) { error = "Couldn’t open a browser on this device." }
                }
                if (error.isNotEmpty()) Text(error, color = muted)
                Box(if (step == PairStep.ConfirmMethod) Modifier else Modifier.focusRequester(actionFocus)) {
                    if (!television && step == PairStep.ConfirmMethod) {
                        TextButton(onClick = { cancel() }) { Text("Change server") }
                    } else Key("Cancel") { error = ""; cancel() }
                }
            }
        }
        if (!television) return@Row
        Spacer(Modifier.width(44.dp))
        Box(Modifier.weight(.65f), contentAlignment = Alignment.Center) {
            approval?.let { link ->
                val qr = remember(link) { linkQR(link.qr) }
                if (qr != null) Image(qr, "Pair this TV", Modifier.size(250.dp))
                else Text("Couldn’t display the QR code. Cancel and try again.")
            } ?: Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val image = remember(setupQR) { setupQR?.let(::linkQR) }
                if (emptyTV && listening && image != null) {
                    Image(image, "Set up with phone", Modifier.size(210.dp))
                    Text("On the same network, open OtoHari on your phone, then Settings → Devices & services → Scan TV QR code.",
                        color = muted, fontSize = 16.sp, lineHeight = 22.sp)
                } else {
                    Text("Pair with your phone.\nOnly save sign-in on a trusted TV.", fontSize = 18.sp, color = muted, lineHeight = 26.sp)
                    if (emptyTV && setupEnded) Key("Retry phone setup") { attempt++ }
                }
            }
        }
    }
}

@Composable
private fun CheckCodeSignIn(client: DroppedNeedle, television: Boolean, close: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf<CodeSignInCheck?>(null) }
    var problem by remember(attempt) { mutableStateOf<String?>(null) }
    val back = remember { FocusRequester() }
    BackHandler(onBack = close)
    if (television) LaunchedEffect(Unit) { withFrameNanos { }; back.requestFocus() }
    LaunchedEffect(attempt) {
        try {
            result = client.codeSignInCheck()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = (e as? LinkFailure)?.explanation ?: "Couldn’t check sign-in options. Check the server address and connection."
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Code sign-in", color = lime, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(client.serverAddress, color = muted)
        result?.let {
            Text(it.phoneStatus, color = lettering)
            Text(it.tvStatus, color = lettering)
            Text(it.guidance(television), color = muted)
        } ?: Text(problem ?: "Checking sign-in options…", color = muted)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.focusRequester(back)) { Key("Back", click = close) }
            if (result != null || problem != null) Key("Check again") {
                if (television) back.requestFocus()
                attempt++
            }
        }
    }
}

internal val LocalServerScanner = staticCompositionLocalOf<Class<out android.app.Activity>?> { null }

@Composable
internal fun ScanQrButton(title: String, scanned: (String) -> Unit) {
    val activity = LocalContext.current
    val scanner = LocalServerScanner.current ?: return
    val launch = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.getStringExtra(Intent.EXTRA_TEXT)?.let(scanned)
        }
    }
    val palette = intArrayOf(ink.toArgb(), lettering.toArgb(), actionFill.toArgb(), actionInk.toArgb(), phoneRaised.toArgb())
    TextButton(onClick = { launch.launch(Intent(activity, scanner).putExtra("scannerColors", palette)) }) { Text(title) }
}

internal fun linkQR(value: String) = runCatching {
    val bits = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 540, 540)
    val pixels = IntArray(bits.width * bits.height) {
        if (bits[it % bits.width, it / bits.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    Bitmap.createBitmap(pixels, bits.width, bits.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}.getOrNull()
