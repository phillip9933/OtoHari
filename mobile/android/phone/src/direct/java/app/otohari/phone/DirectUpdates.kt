package app.otohari.phone

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.otohari.listening.PhoneUpdateSettings
import io.github.phillip9933.appupdater.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val dnUpdateConfig = UpdateConfig(
    owner = "phillip9933",
    repository = "OtoHari",
    tagPrefix = "android-v",
    assetPrefix = "otohari-android-",
)

internal interface UpdateActions {
    fun check()
    fun channel(value: AndroidUpdateChannel)
    fun automatic(enabled: Boolean)
    fun wifi(enabled: Boolean)
    fun download(tag: String)
    fun cancel(tag: String)
    fun dismiss(tag: String)
    fun permission(tag: String)
    fun install(tag: String)
}

/** This entry point exists only in the unsigned direct distribution variant. */
open class DirectActivity : MainActivity(), PhoneUpdateSettings {
    private var updates by mutableStateOf<UpdateManager?>(null)
    private var failed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 26) loadUpdates()
    }

    @RequiresApi(26)
    private fun loadUpdates() {
        failed = false
        val app = applicationContext
        lifecycleScope.launch {
            try {
                updates = withContext(Dispatchers.IO) {
                    UpdateManager.get(app, dnUpdateConfig).also { it.initialize() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    @Composable
    override fun availableVersion(): String? {
        val manager = updates ?: return null
        return remember(manager) {
            manager.state.map { it.reminder() }.distinctUntilChanged()
        }.collectAsState(null).value
    }

    @Composable
    override fun UpdatePage(close: () -> Unit) {
        val manager = updates
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            val state by manager.state.collectAsState()
            val scope = rememberCoroutineScope()
            val controls = remember(manager, scope) { UpdateControls(this, manager, scope) }
            DisposableEffect(controls) {
                lifecycle.addObserver(controls)
                onDispose {
                    lifecycle.removeObserver(controls)
                    controls.leave()
                }
            }
            UpdateScreen(state, controls, controls.allowed, controls.preparing, controls.failure) {
                controls.leave()
                close()
            }
        } else {
            AlertDialog(onDismissRequest = close, title = { Text("App updates") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Installed version " + BuildConfig.VERSION_NAME)
                    InstalledNotes(BuildConfig.VERSION_NAME)
                    when {
                        Build.VERSION.SDK_INT < 26 -> Text("Installing updates from GitHub requires Android 8 or later.")
                        failed -> {
                            Text("Couldn’t read update status.")
                            TextButton({ loadUpdates() }) { Text("Retry") }
                        }
                        else -> Text("Checking installed version…")
                    }
                }
            }, confirmButton = { TextButton(close) { Text("Close") } })
        }
    }
}

internal fun UpdateState.reminder(): String? =
    available?.takeIf { offer }?.let { dnUpdateConfig.versionFromTag(it.tag) }

internal class UpdateFailure(message: String) : Exception(message)
private fun fail(message: String): Nothing = throw UpdateFailure(message)

internal fun UpdateState.reviewed(tag: String): AndroidUpdateRelease =
    available?.takeIf { it.tag == tag } ?: fail("The available update changed. Review it again.")

// A confirmation belongs to a single uninterrupted stay on this screen. Returning
// from Android's permission page never triggers the installer by itself.
internal class InstallWindow {
    private var window: Any? = null
    private var pending = false

    fun enter() { window = Any() }
    fun leave() { window = null }
    fun requireForeground() = window ?: fail("Return to App updates and tap again.")

    suspend fun <T : Any> prepare(
        tag: String,
        state: () -> UpdateState,
        allowed: () -> Boolean,
        verify: suspend () -> T?,
    ): T {
        val screen = requireForeground()
        if (pending) fail("Already preparing an update.")
        fun selected(): AndroidUpdateRelease {
            val current = state()
            if (!current.ready || current.checking || current.downloading) fail("Wait for the download to finish and verify.")
            if (!allowed()) fail("Allow app installs, then tap Install update again.")
            return current.reviewed(tag)
        }
        val release = selected()
        pending = true
        try {
            val intent = verify()
            currentCoroutineContext().ensureActive()
            if (screen !== window) fail("Return to App updates and tap Install update again.")
            if (intent == null) fail(state().error?.description() ?: "Android couldn’t prepare this update.")
            if (release != selected()) fail("The available update changed. Review it again.")
            return intent
        } finally {
            pending = false
        }
    }
}

@RequiresApi(26)
private class UpdateControls(
    private val activity: DirectActivity,
    private val manager: UpdateManager,
    private val scope: CoroutineScope,
) : UpdateActions, DefaultLifecycleObserver {
    private val install = InstallWindow()
    var allowed by mutableStateOf(false)
        private set
    var preparing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    // A transfer belongs to the application. No Activity, Compose state or launch
    // request survives rotation with it.
    private companion object {
        val transfers = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var downloadJob: Deferred<Unit>? = null

        fun transfer(updates: UpdateManager): Deferred<Unit> =
            downloadJob?.takeIf { it.isActive } ?: transfers.async { updates.download() }.also { downloadJob = it }
    }

    override fun onResume(owner: LifecycleOwner) {
        install.enter()
        allowed = canInstall()
    }

    override fun onPause(owner: LifecycleOwner) = leave()
    fun leave() = install.leave()

    private fun canInstall(): Boolean = try {
        activity.packageManager.canRequestPackageInstalls()
    } catch (_: SecurityException) { false }

    private fun runAction(action: suspend () -> Unit) {
        if (preparing) return
        failure = null
        scope.launch {
            try {
                install.requireForeground()
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateFailure) {
                failure = e.message
            } catch (_: ActivityNotFoundException) {
                failure = "Android couldn’t open the requested screen."
            } catch (_: SecurityException) {
                failure = "Android blocked this action. Check the installation permission."
            } catch (_: Exception) {
                failure = "Couldn’t complete the update. Try again."
            }
        }
    }

    override fun check() = runAction {
        val state = manager.state.value
        if (!state.checking && !state.downloading) manager.checkNow()
    }

    override fun channel(value: AndroidUpdateChannel) = runAction {
        if (manager.state.value.channel != value) {
            downloadJob?.cancel()
            manager.setChannel(value)
            if (manager.state.value.automaticChecks) manager.checkNow(force = false)
        }
    }

    override fun automatic(enabled: Boolean) = runAction { manager.setAutomaticChecks(enabled) }
    override fun wifi(enabled: Boolean) = runAction { manager.setWifiDownload(enabled) }

    override fun download(tag: String) = runAction {
        val state = manager.state.value
        state.reviewed(tag)
        if (!state.ready && !state.downloading && !state.checking) transfer(manager).await()
    }

    override fun cancel(tag: String) = runAction {
        synchronized(manager) {
            manager.state.value.reviewed(tag)
            manager.cancelDownload()
            downloadJob?.cancel()
        }
    }

    override fun dismiss(tag: String) = runAction {
        synchronized(manager) {
            manager.state.value.reviewed(tag)
            manager.dismissOffer()
        }
    }

    override fun permission(tag: String) = runAction {
        val state = manager.state.value
        state.reviewed(tag)
        if (!state.ready || state.downloading || state.checking) fail("Download and verify this update first.")
        allowed = canInstall()
        if (!allowed) activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.fromParts("package", activity.packageName, null)))
    }

    override fun install(tag: String) = runAction {
        preparing = true
        try {
            val intent = install.prepare(tag, { manager.state.value }, ::canInstall) { manager.prepareInstall() }
            if (!activity.isFinishing && !activity.isDestroyed) activity.startActivity(intent)
        } finally {
            allowed = canInstall()
            preparing = false
        }
    }
}

internal fun UpdateError.description(): String = when (this) {
    UpdateError.NETWORK -> "Could not reach GitHub to check for updates. Try again later."
    UpdateError.INVALID_RELEASE -> "The GitHub release does not contain a valid Android update."
    UpdateError.DOWNLOAD_FAILED -> "The APK download failed. Check your connection and retry."
    UpdateError.SIZE_MISMATCH, UpdateError.HASH_MISMATCH -> "The download differs from the published APK. Download it again."
    UpdateError.INVALID_APK -> "Android could not read the downloaded APK."
    UpdateError.WRONG_PACKAGE -> "The downloaded APK belongs to another app."
    UpdateError.DEBUG_APK -> "The published APK is a debug build. A release build is required."
    UpdateError.INCOMPATIBLE_SDK -> "This update requires a newer version of Android."
    UpdateError.OLD_VERSION -> "Android already has this version or a newer one."
    UpdateError.VERSION_MISMATCH -> "The APK version differs from the GitHub release."
    UpdateError.SIGNATURE_MISMATCH -> "This APK uses a different signing key from the installed app."
    UpdateError.STORAGE -> "Could not store or read the update. Check available space and retry."
    UpdateError.CANCELLED -> "Download cancelled."
}
