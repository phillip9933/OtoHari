package app.otohari.listening

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.otohari.core.DroppedNeedle
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Declared only by the phone host. The UI binds locally and never serializes credentials. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackService : MediaSessionService() {
    inner class Local : Binder() { val host get() = this@PlaybackService }
    private var media: MediaSession? = null
    private var previewControls: Job? = null
    private var widgetControls: AutoCloseable? = null
    private var taskerControls: AutoCloseable? = null
    private var wearControls: AutoCloseable? = null
    private var audio: LibraryPlayer? = null
    var account: DroppedNeedle.Session? = null
        private set

    private var generation = 0L
    private var restoreAllowed = true
    private val restoring = Mutex()
    private val vault by lazy { DeviceVault(this) }
    var catalog: CarCatalog? = null
        private set
    val remembered get() = catalog != null
    val carToken get() = media?.platformToken
    private var parked: MediaSession? = null
    private var autoChanged: (() -> Unit)? = null
    private val autoSession = AutoSession { catalog }

    fun attachAuto(changed: () -> Unit): android.media.session.MediaSession.Token {
        autoChanged = changed
        if (remembered) return checkNotNull(carToken)
        val session = parked ?: autoSession.create(this).also { parked = it }
        return session.platformToken
    }

    fun detachAuto(changed: () -> Unit) {
        if (autoChanged !== changed) return
        autoChanged = null
        parked?.release()
        parked = null
    }

    suspend fun restore(): DroppedNeedle.Session? = restoring.withLock {
        account?.let { return@withLock it }
        if (!restoreAllowed) return@withLock null
        val before = generation
        val saved = withContext(Dispatchers.IO) { vault.load("otohari") }
        if (before == generation && saved != null) connect(saved, true)
        account
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var waking: Job? = null
    private var downloadAlerts: Job? = null
    private var startingPlayback = false
    private var wakeStart = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A delayed, actionless Media3 foreground start may reach a replacement service
        // after the old player stopped. Acknowledge it without restoring an account.
        val stale = Build.VERSION.SDK_INT >= 26 && intent != null && intent.action == null &&
            audio?.current == null && !isPlaybackOngoing
        if (!stale && intent?.action != HeadsetPlayReceiver.RESUME)
            return super.onStartCommand(intent, flags, startId)

        wakeStart = startId
        if (waking?.isActive == true || isPlaybackOngoing) return START_NOT_STICKY
        if (!promoteForRestore()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (stale) {
            finishRestore()
            return START_NOT_STICKY
        }

        val beforePause = intent?.getLongExtra(HeadsetPlayReceiver.GENERATION, -1)
        fun allowed() = beforePause == HeadsetPlayReceiver.pauseGeneration && restoreAllowed && afterFirstUnlock()
        waking = serviceScope.launch {
            try {
                withTimeout(15_000) {
                    if (!allowed() || !openForHeadset() || !allowed()) return@withTimeout
                    catalog?.resumeHeadset(::allowed)
                    // Media3 may post its notification on a later main-loop tick.
                    while (startingPlayback && audio?.player?.playWhenReady == true &&
                        audio?.player?.playerError == null) delay(30)
                }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* Leave a failed or unavailable restore paused. */ }
            finally { finishRestore() }
        }
        return START_NOT_STICKY
    }

    private suspend fun openForHeadset(): Boolean {
        if (account != null) return remembered
        // LibraryPlayer watches for headphones being unplugged once connected.
        // Cover the earlier interval while the device vault is still opening.
        var unplugged = false
        val guard = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { unplugged = true }
        }
        ContextCompat.registerReceiver(this, guard, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        return try { restore() != null && !unplugged && remembered } finally { unregisterReceiver(guard) }
    }

    // Promote before waiting on Keystore, DN or disk. Media3 takes over the same ID.
    private fun promoteForRestore(): Boolean = try {
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(
                channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID),
                NotificationManager.IMPORTANCE_LOW))
        }
        val note = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentIntent(PlayerLaunch.intent(this))
            .setSilent(true).setOngoing(true).build()
        startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, note)
        startingPlayback = true
        true
    } catch (_: IllegalStateException) { false }
      catch (_: SecurityException) { false }

    private fun finishRestore() {
        if (!startingPlayback) return
        startingPlayback = false
        if (!isPlaybackOngoing) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(wakeStart)
        }
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        super.onUpdateNotification(session, startInForegroundRequired)
        if (startInForegroundRequired) startingPlayback = false
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == LOCAL) Local() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) =
        media?.takeIf { controllerInfo.isTrusted || controllerInfo.uid == applicationInfo.uid }

    fun connect(session: DroppedNeedle.Session, remember: Boolean): LibraryPlayer {
        audio?.let {
            check(session === account)
            return it
        }
        val library = LibraryPlayer(this, session, remember, background = true)
        val downloadsHost = application as? DownloadJob.PhoneHost
        library.downloads?.let { music ->
            if (downloadsHost == null) return@let
            downloadAlerts = serviceScope.launch {
                val alerts = DownloadAlerts(this@PlaybackService, downloadsHost::postDownloadProgress)
                try { music.status.collect { alerts.update(it) } }
                finally { alerts.clear() }
            }
        }
        library.downloads?.observeBackgroundPolicy { policy ->
            downloadsHost?.scheduleDownloads(policy?.unmetered) == true
        }
        account = session
        restoreAllowed = remember
        audio = library
        CarArtworkProvider.nowPlaying = NowPlayingArtwork(serviceScope) { handle -> library.nowPlayingArtwork(handle) }
        generation++
        val car = if (remember) CarCatalog(this, session, library) else null
        catalog = car
        media = if (car == null) {
            MediaSession.Builder(this, QueueTransport(library)).setId("temporary")
                .setBitmapLoader(library.bitmapLoader).setCallback(TransportOnly(library))
                .setSessionActivity(PlayerLaunch.mediaIntent(this)).build()
        } else {
            val existing = parked
            parked = null
            existing?.apply { player = car.transport } ?: autoSession.create(this)
        }
        addSession(requireNotNull(media))
        // The car layout StateFlow emits immediately on attachment and on later edits.
        car?.attachSession(requireNotNull(media)) { autoChanged?.invoke() }
        previewControls = media?.followPreviews(library, serviceScope)
        widgetControls = widgets?.followQueue(library, serviceScope)
        taskerControls = tasker?.attach(this, session, library, serviceScope)
        wearControls = WearHost.bridge.attach(this, session, library, serviceScope)
        return library
    }

    private val widgets get() = (application as? WidgetHost)?.controls
    private val tasker get() = (application as? TaskerHost)?.taskerBridge

    fun closeAccount() {
        generation++
        restoreAllowed = false
        waking?.cancel()
        downloadAlerts?.cancel()
        downloadAlerts = null
        previewControls?.cancel()
        previewControls = null
        val hadCar = remembered
        CarArtworkProvider.nowPlaying = null
        catalog?.close()
        catalog = null
        widgetControls?.close()
        widgetControls = null
        taskerControls?.close()
        taskerControls = null
        wearControls?.close()
        wearControls = null
        audio?.player?.pause()
        media?.let {
            removeSession(it)
            if (hadCar && autoChanged != null) {
                it.player = autoSession.empty
                parked = it
                autoChanged?.invoke()
            } else it.release()
        }
        media = null
        audio?.release()
        audio = null
        account = null
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        autoChanged = null
        parked?.release()
        parked = null
        closeAccount()
        super.onDestroy()
    }

    companion object {
        private const val LOCAL = "app.otohari.BIND_LOCAL"
        fun intent(context: Context) = Intent(context, PlaybackService::class.java).setAction(LOCAL)
    }
}

// Media3 only knows about songs already on its timeline. Keep Next available
// to system controls while the server can supply the following page.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal open class QueueTransport(private val library: LibraryPlayer) :
    androidx.media3.common.ForwardingPlayer(library.player) {
    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands()
        return if (library.nextNeedsRequest) commands.buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build()
        else commands
    }
    override fun isCommandAvailable(command: Int): Boolean =
        super.isCommandAvailable(command) || (command == Player.COMMAND_SEEK_TO_NEXT ||
            command == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) && library.nextNeedsRequest
    override fun hasNextMediaItem(): Boolean = super.hasNextMediaItem() || library.nextNeedsRequest
    override fun seekToNext() {
        library.next()
    }
    override fun seekToNextMediaItem() {
        library.next()
    }
    override fun seekToPrevious() {
        library.previous()
    }
    override fun seekToPreviousMediaItem() {
        library.previous()
    }
    override fun pause() { library.cancelPlayRequest(); super.pause() }
    override fun stop() { library.cancelPlayRequest(); super.stop() }
}

// External controllers may navigate the existing queue but cannot supply media URIs.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal open class TransportOnly(private val library: LibraryPlayer, private val television: Boolean = false) : MediaSession.Callback {
    override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
        // Media3's MediaSessionLegacyStub constructs ControllerInfo(trusted = false) for
        // platform ACTION_MEDIA_BUTTON broadcasts (steering wheel & Bluetooth AVRCP keys).
        // Returning false lets Media3 dispatch standard transport keys through QueueTransport.
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return false
        val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
        if (!television && library.preview.status.value == null &&
            !(key.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT && library.nextNeedsRequest)) return false
        return library.mediaKey(key)
    }

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        if (!controller.isTrusted && controller.uid != android.os.Process.myUid())
            return MediaSession.ConnectionResult.reject()
        val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .remove(Player.COMMAND_SET_MEDIA_ITEM)
            .remove(Player.COMMAND_SET_SHUFFLE_MODE)
            .build()
        return MediaSession.ConnectionResult.accept(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS, commands)
    }
}
