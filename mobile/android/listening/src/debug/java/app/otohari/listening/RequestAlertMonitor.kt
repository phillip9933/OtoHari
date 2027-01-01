package app.otohari.listening

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import app.otohari.core.DroppedNeedle
import app.otohari.core.RequestAlertAccountChanged
import app.otohari.core.RequestLane
import app.otohari.core.RequestNews
import app.otohari.core.RequestWatch
import app.otohari.core.SessionExpired
import app.otohari.core.requestNews
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class RequestAlertState { Off, Starting, Enabled, Failed, Blocked }

/** One process-wide monitor. Opt-in and baseline belong to the saved server/session.
 * The application scope outlives the lazy list item and the Requests screen. */
internal class RequestAlertMonitor(
    context: Context,
    private val saved: () -> DroppedNeedle.Session? = { DeviceVault(context).load("otohari") },
    private val delivery: RequestAlertDelivery = RequestAlertDelivery(context),
    private val ready: () -> Boolean = delivery::ready,
    private val schedule: (Boolean) -> Boolean = delivery::schedule,
    private val post: (RequestNews, Boolean) -> Boolean = delivery::post
) {
    private val prefs = context.getSharedPreferences("request-alerts", Context.MODE_PRIVATE)
    private val playback = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val polling = Mutex()
    private var generation = 0L
    private var starting: Job? = null
    val state = MutableStateFlow(if (prefs.contains("watch")) RequestAlertState.Enabled else RequestAlertState.Off)
    val permission get() = delivery.permission

    // Only check the mode. Loading the playback engine would start queue restoration.
    private fun online(account: DroppedNeedle.Session) = account.mayCheckRequests &&
        !playback.getBoolean("offline." + account.offlineScope, false)

    @Synchronized fun stop(reason: RequestAlertState = RequestAlertState.Off) {
        generation++
        starting?.cancel()
        starting = null
        prefs.edit().clear().apply()
        schedule(false)
        delivery.clear()
        state.value = reason
    }

    @Synchronized private fun stopIfCurrent(ticket: Long, reason: RequestAlertState) {
        if (generation == ticket) stop(reason)
    }

    @Synchronized fun start(owner: String): Job? {
        if (state.value in setOf(RequestAlertState.Starting, RequestAlertState.Enabled)) return null
        val ticket = ++generation
        state.value = RequestAlertState.Starting
        return scope.launch {
            try {
                withTimeout(60_000L) {
                    if (!ready()) return@withTimeout stopIfCurrent(ticket, RequestAlertState.Blocked)
                    val session = requireNotNull(saved())
                    check(session.offlineScope == owner && online(session))
                    val (baseline, _) = session.requestNews(null)
                    val encoded = baseline.encode()
                    check(saved()?.offlineScope == owner && online(session))
                    ensureActive()
                    synchronized(this@RequestAlertMonitor) {
                        if (ticket != generation) return@synchronized
                        if (!ready()) return@synchronized stop(RequestAlertState.Blocked)
                        // A job must never run before its complete baseline is durable.
                        check(prefs.edit().putString("watch", encoded).putString("owner", owner).commit())
                        check(schedule(true))
                        state.value = RequestAlertState.Enabled
                    }
                }
            } catch (_: TimeoutCancellationException) { stopIfCurrent(ticket, RequestAlertState.Failed) }
              catch (e: CancellationException) { throw e }
              catch (_: Exception) { stopIfCurrent(ticket, RequestAlertState.Failed) }
        }.also { starting = it }
    }

    suspend fun poll() = polling.withLock {
        val ticket = synchronized(this) {
            if (state.value != RequestAlertState.Enabled) return@withLock
            generation
        }
        try {
            val account = saved()
            val owner = prefs.getString("owner", null)
            if (account == null || account.offlineScope != owner) return@withLock stopIfCurrent(ticket, RequestAlertState.Off)
            if (!ready()) return@withLock stopIfCurrent(ticket, RequestAlertState.Blocked)
            if (!online(account)) return@withLock
            val previous = RequestWatch.read(prefs.getString("watch", null))
                ?: return@withLock stopIfCurrent(ticket, RequestAlertState.Failed)
            val (watch, news) = account.requestNews(previous)
            if (saved()?.offlineScope != owner) return@withLock stopIfCurrent(ticket, RequestAlertState.Off)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (generation != ticket || !online(account)) return@synchronized
                if (!ready()) return@synchronized stop(RequestAlertState.Blocked)
                if (previous.trackingApprovals && !watch.trackingApprovals) delivery.clearApprovals()
                // A delivery failure must leave that lane eligible at the next interval.
                val personal = post(news, false)
                val reviews = !watch.trackingApprovals || post(news, true)
                val accepted = watch.afterDelivery(previous, personal, reviews)
                if (accepted != previous) prefs.edit().putString("watch", accepted.encode()).commit()
            }
        } catch (e: CancellationException) { throw e }
          catch (_: RequestAlertAccountChanged) { stopIfCurrent(ticket, RequestAlertState.Off) }
          catch (_: SessionExpired) { stopIfCurrent(ticket, RequestAlertState.Off) }
          catch (_: Exception) { /* A failed read retains the checkpoint until the next periodic poll. */ }
    }
}

internal object RequestAlerts {
    const val preview = true
    private var singleton: RequestAlertMonitor? = null

    @Synchronized fun monitor(context: Context) = singleton ?:
        RequestAlertMonitor(context.applicationContext).also { singleton = it }

    fun reset(context: Context) {
        if (context.packageName == "app.otohari.phone") monitor(context).stop()
    }

    fun requested(context: Context, intent: Intent): RequestLane? =
        RequestAlertDelivery.requested(context, intent)
}

class RequestCheckJob : JobService() {
    private var worker: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (worker != null || packageName != "app.otohari.phone") return false
        worker = CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(60_000L) { withContext(Dispatchers.IO) { RequestAlerts.monitor(applicationContext).poll() } }
            } finally {
                if (worker === coroutineContext.job) {
                    worker = null
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val active = worker
        worker = null
        active?.cancel()
        return false
    }
}
