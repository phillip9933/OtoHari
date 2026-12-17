package app.otohari.listening

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import app.otohari.core.DownloadIndex
import kotlinx.coroutines.*

/** Phone only. No account, music IDs, or credentials ever enter the system job. */
class DownloadJob : JobService() {
    interface PhoneHost {
        /** Null disables scheduling. Otherwise the value specifies the network constraint. */
        fun scheduleDownloads(unmetered: Boolean?): Boolean
        fun postDownloadProgress(id: Int, notification: android.app.Notification)
    }

    companion object {
        const val INTERVAL = DownloadIndex.REFRESH_INTERVAL
    }

    private var worker: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (worker != null) return false
        val host = CompletableDeferred<PlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                host.complete((binder as PlaybackService.Local).host)
            }
            override fun onServiceDisconnected(name: ComponentName) { worker?.cancel() }
        }
        if (!bindService(PlaybackService.intent(this), connection, BIND_AUTO_CREATE)) return false
        worker = CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val service = withTimeout(30_000) { host.await() }
                // Reuse the UI's store and its queue protections, even on a cold start.
                if (service.restore() == null) (application as? PhoneHost)?.scheduleDownloads(null)
                else service.catalog?.refreshDownloads()
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* Leave the index intact for the next scheduled check. */ }
              finally {
                  unbindService(connection)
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
