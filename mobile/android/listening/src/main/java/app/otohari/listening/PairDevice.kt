package app.otohari.listening

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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

internal fun directOptions(television: Boolean, allowed: Boolean, updates: PhoneUpdateSettings?) =
    updates?.takeIf { !television && allowed }

internal fun pairingError(error: Exception, localHttp: Boolean, language: AppLanguage): String = when {
    error is LinkFailure -> error.explanation
    localHttp -> language[InterfaceLabel.HttpUnavailable]
    else -> "Check your DN HTTPS address and app registration."
}

private fun addressField(value: String) = TextFieldValue(value, selection = TextRange(value.length))

private enum class CredentialForm { Password, Token }

private enum class PairStep { Idle, Checking, ConfirmMethod, Browser, Waiting }

@Composable
internal fun PairDevice(name: String, television: Boolean, clientID: String,
                        openBrowser: suspend (String) -> String?,
                        clientFor: (String, String) -> DroppedNeedle = ::DroppedNeedle,
                        pendingPages: List<String> = emptyList(),
                        retrySignOut: () -> Unit = {},
                        foreground: Boolean = true,
                        updateHost: PhoneUpdateSettings? = LocalPhoneUpdates.current,
                        linked: (DroppedNeedle.Session) -> Unit) {
    val language = LocalLanguage.current.active
    val updates = directOptions(television, serverRequestsAllowed, updateHost)
    val localHttpAllowed = updates != null || (television && serverRequestsAllowed)
    var updating by remember(updates) { mutableStateOf(false) }
    var field by remember { mutableStateOf(addressField(ServerAddress.DEFAULT)) }
    val server = field.text
    var allowHttp by remember(localHttpAllowed) { mutableStateOf(false) }
    val http = server.startsWith("http://", ignoreCase = true)
    var proxy by remember(server, clientID) { mutableStateOf<DroppedNeedle?>(null) }
    var editProxy by remember { mutableStateOf(false) }
    val base = remember(server, clientID, allowHttp) {
        runCatching {
            when {
                allowHttp && localHttpAllowed -> DroppedNeedle.localDevice(server, clientID)
                http -> null
                else -> clientFor(ServerAddress.resolved(server), clientID)
            }
        }.getOrNull()
    }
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
    if (client != null && (!television || allowHttp)) when (credentials) {
        CredentialForm.Password -> return PasswordSignIn(checkNotNull(method?.passwords), name, linked) { credentials = null }
        CredentialForm.Token -> return TokenSignIn(client, name, linked) { credentials = null }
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
    if (updating && updates != null) {
        updates.UpdatePage { updating = false }
        return
    }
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
                    Text("This TV stays signed in until you sign out.", color = muted)
                }
            },
            confirmButton = { PrimaryButton(onClick = {
                if (foreground && offer === phoneOffer && offer.code.isActive) {
                    field = addressField(offer.address)
                    proxy = null
                    error = ""
                    retry = true
                    step = PairStep.Checking
                }
            }) { Text(language[InterfaceLabel.ServerContinue]) } },
            dismissButton = { TextButton(onClick = stop) { Text(language[InterfaceLabel.Cancel]) } })
    }
    BackHandler(step != PairStep.Idle) { cancel() }
    LaunchedEffect(step) {
        try {
            when (step) {
                PairStep.Checking -> {
                    val choice = checkNotNull(client).pairing(allowBrowser = !television)
                    ensureActive()
                    if (step != PairStep.Checking) return@LaunchedEffect
                    if (choice.usesPlex || allowHttp) phoneOffer?.code?.cancel()
                    method = choice
                    step = if (!television || choice.usesPlex || allowHttp) PairStep.ConfirmMethod else PairStep.Waiting
                }
                PairStep.Browser -> {
                    val choice = checkNotNull(method)
                    val account = choice.browser(name, openBrowser)
                    ensureActive()
                    if (method === choice && step == PairStep.Browser) linked(account)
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
                    if (method === choice) linked(account)
                }
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (step == PairStep.Idle) return@LaunchedEffect
            error = pairingError(e, allowHttp, language)
            cancel()
        }
    }
    val addressFocus = remember { FocusRequester() }
    fun withServer(action: () -> Unit) {
        if (base == null) {
            error = when {
                allowHttp -> when (ServerAddress.localHttpIssue(server)) {
                    ServerAddress.HttpIssue.UnsupportedHost -> language[InterfaceLabel.HttpLocal]
                    ServerAddress.HttpIssue.InvalidAddress, null -> language[InterfaceLabel.HttpInvalid]
                }
                http && localHttpAllowed -> language[InterfaceLabel.HttpConsent]
                else -> language[InterfaceLabel.HttpsRequired]
            }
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
                    Text(language[InterfaceLabel.ConnectServer], Modifier.padding(top = 54.dp), color = lime,
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text(language[InterfaceLabel.ConnectInfo], color = muted)
                }
            }
            if (step == PairStep.Idle) {
                OutlinedTextField(field, { input ->
                    val value = ServerAddress.edited(input.text)
                    field = if (value == input.text) input else addressField(value)
                    if (value != server) {
                        if (!value.startsWith("http://", ignoreCase = true)) allowHttp = false
                        error = ""
                    }
                }, singleLine = true,
                    placeholder = { if (!television) Text("https://music.example.com") },
                    label = { Text(language[InterfaceLabel.ServerAddress]) }, modifier = Modifier.fillMaxWidth().focusRequester(addressFocus),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = if (television) KeyboardActions(onDone = { proceedFocus.requestFocus() })
                        else KeyboardActions(onDone = { withServer { step = PairStep.Checking } }))
                if (localHttpAllowed) {
                    if (television) {
                        Key("${language[InterfaceLabel.AllowHttp]} · ${if (allowHttp) language[InterfaceLabel.SignalEnabled] else language[InterfaceLabel.SignalDisabled]}", allowHttp) {
                            val next = !allowHttp
                            field = addressField(ServerAddress.switching(server, next))
                            allowHttp = next
                            proxy = null
                            error = ""
                        }
                    } else {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(allowHttp, role = Role.Switch) {
                            field = addressField(ServerAddress.switching(server, it))
                            allowHttp = it
                            proxy = null
                            error = ""
                        }, verticalAlignment = Alignment.CenterVertically) {
                            Text(language[InterfaceLabel.AllowHttp], Modifier.weight(1f), color = lettering)
                            ListeningSwitch(allowHttp, null)
                        }
                    }
                    if (allowHttp) Text(language[InterfaceLabel.HttpWarning], color = warning)
                    else if (http && error.isEmpty()) Text(language[InterfaceLabel.HttpPrompt], color = warning)
                }
                if (error.isNotEmpty()) Text(error, color = warning)
                if (television) Text("This TV stays signed in until you sign out.", color = muted)
                Box(Modifier.focusRequester(proceedFocus)) {
                    PairAction(language[InterfaceLabel.ServerContinue], television, primary = true) {
                        withServer { retry = true; step = PairStep.Checking }
                    }
                }
                if (!television) ScanQrButton(language[InterfaceLabel.ScanServer]) { text ->
                    val address = ServerQr.address(text)
                    if (address == null) error = "Scan the HTTPS server address. Approve a TV from Devices or your phone’s camera."
                    else {
                        allowHttp = false
                        field = addressField(address)
                        proxy = null
                        advanced = false
                        error = ""
                    }
                }
                if (television || client != null) {
                    val label = if (advanced) language[InterfaceLabel.HideAdvanced] else if (proxy != null) language[InterfaceLabel.AdvancedProxy] else language[InterfaceLabel.AdvancedSettings]
                    if (television) Key(label) { advanced = !advanced }
                    else TextButton(onClick = { advanced = !advanced }) { Text(label) }
                    if (advanced) {
                        if (!allowHttp) PairAction(if (proxy == null) language[InterfaceLabel.ProxyAuth] else language[InterfaceLabel.ProxyOn], television) {
                            withServer { editProxy = true }
                        }
                        if (!allowHttp && client != null) PairAction(language[InterfaceLabel.CheckCodeSignIn], television) { showCheck = true }
                        if (!television && error.isNotEmpty()) {
                            PairAction(language[InterfaceLabel.UseDeviceToken], false) { withServer { credentials = CredentialForm.Token } }
                        }
                    }
                }
                if (updates != null) TextButton(onClick = { updating = true }) { Text(language[InterfaceLabel.AppUpdates]) }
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
                    Text(if (television && !allowHttp) "Sign in with Plex" else language[InterfaceLabel.SignInDN], fontSize = 22.sp)
                    Text(choice.address, color = lime)
                    if (allowHttp) Text(language[InterfaceLabel.HttpWarning], color = warning)
                    if (television && allowHttp) {
                        val passwords = choice.passwords
                        if (passwords != null) {
                            val label = if (passwords.choices == listOf(DroppedNeedle.PasswordMethod.Jellyfin))
                                language[InterfaceLabel.JellyfinSignIn] else language[InterfaceLabel.UsePassword]
                            Box(Modifier.focusRequester(actionFocus)) {
                                Key(label) { credentials = CredentialForm.Password }
                            }
                            Key(language[InterfaceLabel.UseDeviceToken]) { credentials = CredentialForm.Token }
                        } else {
                            Text(language[InterfaceLabel.NoSignInMethods], color = muted)
                            Box(Modifier.focusRequester(actionFocus)) {
                                Key(language[InterfaceLabel.UseDeviceToken]) { credentials = CredentialForm.Token }
                            }
                        }
                    } else if (television) {
                        Text("Only approve sign-in if you recognize this server.", color = muted)
                        Box(Modifier.focusRequester(actionFocus)) {
                            Key(language[InterfaceLabel.ContinuePlex]) { step = PairStep.Waiting }
                        }
                    } else {
                        val options = choice.phoneMethods
                        for ((index, option) in options.withIndex()) {
                            if (index > 0 && !more) break
                            val label = when (option) {
                                PhoneMethod.Code -> language[InterfaceLabel.CodeSignIn]
                                PhoneMethod.Browser -> language[InterfaceLabel.ContinueBrowser]
                                PhoneMethod.Plex -> language[InterfaceLabel.ContinuePlex]
                                PhoneMethod.Password -> if (choice.passwords?.choices == listOf(DroppedNeedle.PasswordMethod.Jellyfin))
                                    language[InterfaceLabel.JellyfinSignIn] else language[InterfaceLabel.UsePassword]
                            }
                            if (option == PhoneMethod.Code) {
                                Text(if (choice.codeSupportsSso) language[InterfaceLabel.BrowserSso]
                                    else language[InterfaceLabel.BrowserHint], color = muted)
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
                                Text(if (more) language[InterfaceLabel.HideOtherSignIn] else language[InterfaceLabel.OtherSignIn])
                            }
                        }
                        if (options.isEmpty()) Text(language[InterfaceLabel.NoSignInMethods], color = muted)
                        if (more || options.isEmpty()) PairAction(language[InterfaceLabel.UseDeviceToken], false) { credentials = CredentialForm.Token }
                    }
                } else if (step == PairStep.Browser) {
                    Text(language[InterfaceLabel.WaitingBrowser], color = lime)
                } else if (link == null) Text(language[InterfaceLabel.ContactingServer], color = muted)
                else if (method?.usesPlex == true) {
                    Text(if (television) "Scan with your phone to approve DroppedNeedle at app.plex.tv."
                        else language[InterfaceLabel.PlexApproval])
                    Text(link.address, color = muted)
                    Text(language[InterfaceLabel.WaitingPlex], color = lime)
                } else {
                    Text(if (television) "On your phone, open OtoHari → Settings → Account → Devices & services → Scan TV QR code. Or enter the code at" else language[InterfaceLabel.ConfirmBrowser],
                        color = muted)
                    Text(link.address, color = muted)
                    Text(link.code, color = lime, fontSize = 38.sp, fontWeight = FontWeight.Bold)
                }
                if (!television && link != null) Key(language[InterfaceLabel.OpenBrowser]) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, link.qr.toUri())) }
                    catch (_: android.content.ActivityNotFoundException) { error = "Couldn’t open a browser on this device." }
                }
                if (error.isNotEmpty()) Text(error, color = muted)
                Box(if (step == PairStep.ConfirmMethod) Modifier else Modifier.focusRequester(actionFocus)) {
                    if (!television && step == PairStep.ConfirmMethod) {
                        TextButton(onClick = { cancel() }) { Text(language[InterfaceLabel.ChangeServer]) }
                    } else Key(language[InterfaceLabel.Cancel]) { error = ""; cancel() }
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
                    Text("On the same network, open OtoHari on your phone, then Settings → Account → Devices & services → Scan TV QR code.",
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
    val language = LocalLanguage.current.active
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
            problem = (e as? LinkFailure)?.explanation ?: language[InterfaceLabel.CheckMethodsFailed]
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(language[InterfaceLabel.CodeStatus], color = lime, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(client.serverAddress, color = muted)
        result?.let {
            Text(it.phoneStatus, color = lettering)
            Text(it.tvStatus, color = lettering)
            Text(it.guidance(television), color = muted)
        } ?: Text(problem ?: language[InterfaceLabel.CheckingMethods], color = muted)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.focusRequester(back)) { Key(language[InterfaceLabel.Back], click = close) }
            if (result != null || problem != null) Key(language[InterfaceLabel.CheckAgain]) {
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
