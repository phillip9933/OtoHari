package app.droppedneedle.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import app.otohari.core.DroppedNeedle
import app.otohari.core.Listen
import app.otohari.core.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** SQLite and the one-shot submission contract are shared with the shipping playback service. */
class OfflineListening internal constructor(context: Context, private val session: DroppedNeedle.Session) {
    data class Status(val enabled: Boolean, val pending: Long = 0, val failed: Boolean = false, val ready: Boolean = false)
    private companion object {
        // Serialize disk work across player lifetimes. Never block a completed play on network I/O.
        val writes = Executors.newSingleThreadExecutor()
        val sender = Executors.newSingleThreadExecutor()
        private var instance: OfflinePlayStore? = null
        @Synchronized fun open(context: Context) = instance ?: OfflinePlayStore(context,
            File(context.noBackupFilesDir, "offline-history.sqlite")).also { instance = it }
    }
    private val store = open(context)
    private val account = session.offlineScope
    private val prefs = context.getSharedPreferences("listen-privacy", Context.MODE_PRIVATE)
    private val revision = AtomicLong(prefs.getLong(account, 0))
    private val enabled get() = revision.get() % 2 == 0L
    private val state = MutableStateFlow(Status(enabled))
    val status = state.asStateFlow()
    private val network = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var closed = false
    private val discardVersion = AtomicLong()
    private val recovery = CoroutineScope(Dispatchers.Main.immediate)
    private val listener = object : ConnectivityManager.NetworkCallback() {
        private var previous = network?.activeNetwork
        override fun onLost(network: Network) {
            if (previous == network) previous = null
        }
        override fun onAvailable(network: Network) {
            val changed = previous != network
            previous = network
            if (!session.usingCachedProfile.value) return wake()
            if (!changed) return
            // A phone that booted offline might stay on Downloads after a network returns.
            recovery.launch {
                if (!closed && enabled) try {
                    session.recheckCachedProfile()
                } catch (_: java.io.IOException) {
                    // A later successful browse or path change can still wake the journal.
                } catch (_: org.json.JSONException) { /* Invalid profile response. */ }
            }
        }
    }
    private fun now() = System.currentTimeMillis() / 1000
    internal fun online() = !session.offlineOnly && !session.usingCachedProfile.value && network?.activeNetwork != null
    internal fun networkPolicyChanged() = wake()
    private fun allowed() = !closed && enabled && discardVersion.get() % 2 == 0L && online()

    init {
        recovery.launch {
            session.usingCachedProfile.drop(1).collect { cached -> if (!cached) wake() }
        }
        runCatching { network?.registerDefaultNetworkCallback(listener) }
        // A restored session may already be online. Queue behind the old player's
        // last writes and claims instead of relying on another network change.
        write {
            store.prune(now())
            wake()
        }
    }

    private fun write(change: () -> Unit) {
        writes.execute {
            try {
                change()
                val count = store.count(account)
                state.update { it.copy(pending = count, failed = false, ready = true) }
            } catch (_: RuntimeException) {
                state.update { it.copy(failed = true) }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        if (closed || enabled == value) return
        val next = revision.incrementAndGet()
        prefs.edit().putLong(account, next).apply()
        state.update { it.copy(enabled = value) }
        if (value) wake()
    }

    fun discard() {
        val version = discardVersion.updateAndGet { (it + 1) or 1L }
        write {
            store.discard(account)
            if (discardVersion.compareAndSet(version, version + 1)) wake()
        }
    }

    internal fun route(track: Track) = if (online()) null else Listen.Offline(track, now(), revision.get())

    internal fun record(event: Listen.Event) {
        if (closed) return
        write {
            if (event.offlineRevision == revision.get() && enabled) {
                store.prune(now())
                store.add(account, event.body, now())
                wake()
            }
        }
    }

    private var requested = false
    @Synchronized private fun wake() {
        if (requested || !allowed()) return
        requested = true
        sender.execute {
            synchronized(this) { requested = false }
            try {
                val through = store.last(account)
                val epoch = discardVersion.get()
                val privacy = revision.get()
                fun permitted() = allowed() && epoch == discardVersion.get() && privacy == revision.get()
                while (permitted()) {
                    val claim = store.claim(account, through, now()) ?: break
                    if (session.retryOfflinePlay(claim.body) { permitted() && !store.discarded(claim) }) {
                        if (claim.started >= now() - OfflinePlayStore.MAX_AGE) store.retry(claim)
                        break
                    }
                }
                write { store.prune(now()) }
            } catch (_: RuntimeException) {
                state.update { it.copy(failed = true) }
            }
        }
    }

    internal fun close(forget: Boolean) {
        if (closed) return
        closed = true
        recovery.cancel()
        runCatching { network?.unregisterNetworkCallback(listener) }
        if (forget) discard()
    }
}
