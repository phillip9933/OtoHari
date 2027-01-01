package app.otohari.listening

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaSession
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun ListeningActivityTheme(playPolicy: (() -> String)?, scanner: Class<out ComponentActivity>?,
                                   updates: PhoneUpdateSettings?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalServerScanner provides scanner, LocalPlayPolicy provides playPolicy,
        LocalPhoneUpdates provides updates) {
        MaterialTheme(colorScheme = darkColorScheme(), content = content)
    }
}

abstract class ListeningActivity(private val television: Boolean) : ComponentActivity() {
    protected open val playPolicy: (() -> String)? get() = null
    open val serverScanner: Class<out ComponentActivity>? get() = null
    protected open suspend fun authorizeBrowser(address: String): String? = null
    private var audio: LibraryPlayer? = null

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        audio?.speakerKey(event) == true || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        audio?.speakerKey(event) == true || super.onKeyUp(keyCode, event)

    private var mediaSession: MediaSession? = null
    private var previewControls: kotlinx.coroutines.Job? = null

    private var service by mutableStateOf<PlaybackService?>(null)
    private var bound = false
    private val playlists = PlaylistLaunch()
    private var openPlayer by mutableStateOf(false)
    private var fromMedia by mutableStateOf(false)
    private var foreground by mutableStateOf(false)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as PlaybackService.Local).host
        }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun attach(library: LibraryPlayer) {
        if (!television) return
        library.enterTelevision()
        if (mediaSession == null) mediaSession = MediaSession.Builder(this, QueueTransport(library))
            .setBitmapLoader(library.bitmapLoader).setCallback(TransportOnly(library, television = true))
            .setSessionActivity(PlayerLaunch.intent(this)).build()
        if (previewControls == null) previewControls = mediaSession?.followPreviews(library, lifecycleScope)
    }

    private fun detach() {
        previewControls?.cancel()
        previewControls = null
        mediaSession?.release()
        mediaSession = null
    }

    override fun onStart() {
        super.onStart()
        audio?.let { attach(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val media = !television && PlayerLaunch.mediaRequested(this, intent)
        if (media || PlayerLaunch.requested(this, intent)) {
            fromMedia = media
            playlists.dismiss()
            playlists.dismissSong()
            openPlayer = true
        } else if (!television && playlists.receive(this, intent)) {
            openPlayer = false
            fromMedia = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("openPlayer", openPlayer)
        outState.putBoolean("fromMedia", openPlayer && fromMedia)
        outState.putString(PlaylistLaunch.EXTRA, playlists.pending)
        outState.putBoolean("openDownloads", playlists.downloads)
        outState.putString("sharedSong", playlists.sharedSong)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!television) WindowCompat.setDecorFitsSystemWindows(window, false)
        fromMedia = !television && (savedInstanceState?.getBoolean("fromMedia") ?: PlayerLaunch.mediaRequested(this, intent))
        openPlayer = fromMedia || (savedInstanceState?.getBoolean("openPlayer") ?: PlayerLaunch.requested(this, intent))
        if (!television) {
            if (savedInstanceState == null) playlists.receive(this, intent)
            else playlists.restore(savedInstanceState.getString(PlaylistLaunch.EXTRA), savedInstanceState.getBoolean("openDownloads"),
                savedInstanceState.getString("sharedSong"))
        }
        if (!television) bound = bindService(PlaybackService.intent(this), connection, BIND_AUTO_CREATE)
        val settings = getSharedPreferences("install", MODE_PRIVATE)
        val device = if (television) "Android TV" else "Android"
        val name = settings.getString("device", null) ?: "$device · ${UUID.randomUUID().toString().take(6)}"
            .also { settings.edit { putString("device", it) } }
        val vault = DeviceVault(applicationContext)
        val clientID = if (television) "otohari-tv" else "otohari"
        setContent {
            ListeningActivityTheme(playPolicy, serverScanner, this@ListeningActivity as? PhoneUpdateSettings) {
                val host = service
                if (!television && host == null) {
                    if (bound) CircularProgressIndicator() else Text("Reopen OtoHari to start playback.")
                    return@ListeningActivityTheme
                }
                var remembered by remember { mutableStateOf(false) }
                var session by remember { mutableStateOf<DroppedNeedle.Session?>(null) }
                var busy by remember { mutableStateOf(true) }
                var locked by remember { mutableStateOf(false) }
                var notice by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    try {
                        session = if (host != null) host.restore() else withContext(Dispatchers.IO) { vault.load(clientID) }
                        remembered = host?.remembered ?: (session != null)
                    }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { locked = true }
                    if (session == null) openPlayer = false
                    busy = false
                }
                var pendingPages by remember { mutableStateOf(emptyList<String>()) }
                var retry by remember { mutableIntStateOf(0) }
                LaunchedEffect(foreground, locked, busy, retry) {
                    if (!foreground || busy || locked) return@LaunchedEffect
                    var interval = 30_000L
                    while (true) {
                        try {
                            val work = withContext(Dispatchers.IO) { vault.pending(clientID) }
                            pendingPages = work.map { it.page }.distinct()
                            if (work.isEmpty()) break
                            for (item in work) {
                                try {
                                    item.revoke()
                                    withContext(Dispatchers.IO) { vault.complete(clientID, item.id) }
                                } catch (e: CancellationException) { throw e }
                                  catch (_: Exception) { /* Offline or an unconfirmed proxy response. */ }
                            }
                            pendingPages = withContext(Dispatchers.IO) { vault.pending(clientID).map { it.page }.distinct() }
                            if (pendingPages.isEmpty()) break
                        } catch (e: CancellationException) { throw e }
                          catch (_: Exception) { break } // Try the vault again on resume.
                        delay(interval)
                        interval = (interval * 2).coerceAtMost(900_000L)
                    }
                }
                LaunchedEffect(busy, session, playlists.pending, playlists.downloads, playlists.requestLane) {
                    if (!busy && session == null) playlists.dismiss()
                }
                val account = session
                val context = LocalContext.current
                val current = remember(account) {
                    account?.let { host?.connect(it, remembered) ?: LibraryPlayer(context, it, remembered) }
                }
                var surface by remember(current) { mutableStateOf(ArtworkSurface()) }
                if (surface.fullscreenFireplace) DisposableEffect(window) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    val previous = controller.systemBarsBehavior
                    val bars = WindowInsetsCompat.Type.systemBars()
                    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(bars)
                    onDispose {
                        controller.show(bars)
                        controller.systemBarsBehavior = previous
                    }
                }
                val dockIme = remember { DockImeHost() }
                CompositionLocalProvider(LocalDockImeHost provides dockIme,
                    LocalDockEdges provides phoneDockEdges(!television && !surface.immersive && !surface.fullscreenFireplace)) {
                    ListeningTheme(current, surface, foreground, television) {
                        ListeningColumn(current, television, Modifier.fillMaxSize().onPreviewKeyEvent { audio?.mediaKey(it.nativeKeyEvent) == true }
                            .listeningWindowInsets(surface, dockIme.hasDock)
                            .listeningInsets(television) { surface.immersive }) {
                        if (notice.isNotEmpty()) AlertDialog(onDismissRequest = { notice = "" },
                            text = { Text(notice) }, confirmButton = { Key("OK") { notice = "" } })
                        if (busy) CircularProgressIndicator()
                        else if (locked) {
                            Text("Couldn’t access saved sign-in. Reopen the app or forget this device and pair again.", color = muted)
                            Key("Forget saved sign-in") {
                                scope.launch {
                                    try { withContext(Dispatchers.IO) { vault.clear() }; locked = false }
                                    catch (_: Exception) { notice = "Couldn’t clear saved sign-in." }
                                }
                            }
                        } else if (account == null) {
                            fun pair(linked: DroppedNeedle.Session) {
                                busy = true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { vault.pair(clientID, linked, remember = true) }
                                        remembered = true
                                        session = linked
                                    } catch (e: CancellationException) { throw e }
                                      catch (e: SignOutPending) { notice = e.message.orEmpty() }
                                      catch (_: Exception) {
                                          notice = "Couldn’t check saved sign-ins. Retry server sign-out or reopen OtoHari."
                                      } finally { busy = false }
                                }
                            }
                            CompositionLocalProvider(LocalLanguage provides rememberLanguage()) {
                                PairDevice(name, television, clientID, ::authorizeBrowser,
                                    pendingPages = pendingPages, retrySignOut = { retry++ }, foreground = foreground, linked = ::pair)
                            }
                        } else {
                            val library = requireNotNull(current)
                            DisposableEffect(library) {
                                audio = library
                                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) attach(library)
                                onDispose { detach(); audio = null; if (television) library.release() }
                            }
                            Library(account, library, television, foreground, { surface = it }, playlists, openPlayer,
                                { openPlayer = false }, fromMedia = fromMedia, onSignOut = {
                                if (!busy) {
                                    busy = true
                                    openPlayer = false
                                    playlists.dismiss()
                                    playlists.dismissSong()
                                    library.forgetQueue()
                                    host?.closeAccount()
                                    session = null
                                    val saved = remembered
                                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                        try {
                                            withContext(NonCancellable + Dispatchers.IO) { vault.signOut(clientID, account, saved) }
                                        } catch (_: Exception) { locked = true }
                                        retry++
                                        try { account.viewedMedia?.forget() }
                                        catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { notice = "Couldn’t clear cached artwork and lyrics." }
                                        if (!saved || locked) scope.launch {
                                            try { account.revoke() }
                                            catch (e: CancellationException) { throw e }
                                            catch (_: Exception) { notice = "Remove this device in DroppedNeedle Profile → Sessions to finish signing out." }
                                        }
                                        busy = false
                                    }
                                }
                            })
                        }
                    }
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
    }

    override fun onPause() {
        foreground = false
        audio?.preview?.close()
        super.onPause()
    }

    override fun onStop() {
        detach()
        if (television) audio?.leaveTelevision()
        audio?.checkpoint()
        super.onStop()
        if (!television && !isChangingConfigurations) PhoneLauncher.onStop(this)
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}

// Edge-to-edge players apply safe drawing insets to their own controls.
internal fun Modifier.listeningWindowInsets(surface: ArtworkSurface, hasDock: Boolean): Modifier =
    if (surface.fullscreenFireplace || surface.landscapeSkin) this
    else systemBarsPadding().displayCutoutPadding().then(if (hasDock) Modifier else Modifier.imePadding())

// Library reports its new surface in SideEffect. Read it during measurement so
// the first frame after leaving Now Playing already has the destination margins.
internal fun Modifier.listeningInsets(television: Boolean, immersive: () -> Boolean) = layout { child, bounds ->
    val full = immersive()
    val x = if (full) 0 else (if (television) 42.dp else PhoneSideInset).roundToPx()
    val y = if (full) 0 else (if (television) 26.dp else PhoneEndInset).roundToPx()
    val placeable = child.measure(bounds.offset(-2 * x, -2 * y))
    layout((placeable.width + 2 * x).coerceAtMost(bounds.maxWidth),
        (placeable.height + 2 * y).coerceAtMost(bounds.maxHeight)) { placeable.placeRelative(x, y) }
}

@Composable
internal fun EntryKey(label: String, focus: Boolean, selected: Boolean = false, click: () -> Unit) {
    val target = remember { FocusRequester() }
    Box(Modifier.focusRequester(target)) { Key(label, selected, click) }
    LaunchedEffect(Unit) {
        if (focus) {
            withFrameNanos { }
            target.requestFocus()
        }
    }
}

@Composable
internal fun Key(label: String, selected: Boolean = false, click: () -> Unit) =
    LabeledKey(label, null, selected, click)

@Composable
internal fun LabeledKey(label: String, description: String?, selected: Boolean = false, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val style = LocalDeviceStyle.current
    val shape = style?.let { androidx.compose.foundation.shape.RoundedCornerShape(it.corners.dp) } ?: ButtonDefaults.shape
    val phone = !LocalTelevision.current
    val highlighted = focused || (phone && selected)
    val roles = LocalRolePalette.current
    val edge = if (focused) roles?.focus else if (highlighted) roles?.actionEdge else null
    val fill = if (phone) phoneRaised else panel
    val target = if (phone) Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp) else Modifier.widthIn(min = 44.dp)
    val translucent = !highlighted && LocalInterface.current.surface != app.otohari.core.PanelSurface.Solid
    Button(onClick = click, shape = shape,
        border = edge?.let { androidx.compose.foundation.BorderStroke(if (focused) 2.dp else 1.dp, rgb(it)) },
        modifier = target.then(if (translucent) Modifier.phonePanel(fill, shape) else Modifier)
            .semantics {
                if (description != null) contentDescription = description
                if (phone && selected) this.selected = true
            }.onFocusChanged { focused = it.isFocused },
        contentPadding = PaddingValues(horizontal = (style?.spacing ?: 10).dp, vertical = ((style?.spacing ?: 16) / 2).dp),
        colors = ButtonDefaults.buttonColors(if (highlighted) actionFill else if (translucent) androidx.compose.ui.graphics.Color.Transparent else fill,
            if (highlighted) actionInk else if (selected) lime else lettering)) {
        if (phone && selected) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_check), null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(label, fontSize = 14.sp)
    }
}
