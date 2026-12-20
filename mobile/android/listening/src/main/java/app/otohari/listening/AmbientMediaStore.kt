package app.otohari.listening

import android.content.Context
import app.otohari.core.AmbientDownloadState
import app.otohari.core.AmbientScene
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class AmbientMediaStore internal constructor(
    private val directory: File,
    private val openConnection: (String) -> HttpURLConnection = ::defaultConnection,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val jobs = mutableMapOf<AmbientScene, Job>()
    private val lock = Any()
    private val _states = MutableStateFlow(readInitialStates())
    val states: StateFlow<Map<AmbientScene, AmbientDownloadState>> = _states.asStateFlow()

    private fun readInitialStates(): Map<AmbientScene, AmbientDownloadState> =
        AmbientScene.entries.associateWith { scene ->
            if (verifiedFile(scene) != null) AmbientDownloadState.Downloaded
            else AmbientDownloadState.NotDownloaded
        }

    fun verifiedFile(scene: AmbientScene): File? {
        val file = File(directory, scene.filename)
        return if (file.isFile && file.length() == scene.expectedBytes) file else null
    }

    fun downloadedBytes(): Long = AmbientScene.entries.sumOf { verifiedFile(it)?.length() ?: 0L }

    fun refresh() {
        synchronized(lock) {
            _states.update { current ->
                AmbientScene.entries.associateWith { scene ->
                    if (jobs[scene]?.isActive == true) current[scene] ?: AmbientDownloadState.NotDownloaded
                    else if (verifiedFile(scene) != null) AmbientDownloadState.Downloaded
                    else AmbientDownloadState.NotDownloaded
                }
            }
        }
    }

    fun download(scene: AmbientScene) {
        synchronized(lock) {
            if (jobs[scene]?.isActive == true) return
            if (verifiedFile(scene) != null) {
                setState(scene, AmbientDownloadState.Downloaded)
                return
            }
            setState(scene, AmbientDownloadState.Downloading(0L, scene.expectedBytes))
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    fetchAndVerify(scene)
                    synchronized(lock) {
                        if (isActive) setState(scene, AmbientDownloadState.Downloaded)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    synchronized(lock) {
                        if (isActive) setState(scene, AmbientDownloadState.Failed("Couldn’t download video. Check your connection."))
                    }
                } finally {
                    synchronized(lock) { if (jobs[scene] == coroutineContext[Job]) jobs.remove(scene) }
                }
            }
            jobs[scene] = job
            job.start()
        }
    }

    fun cancel(scene: AmbientScene) {
        synchronized(lock) {
            jobs.remove(scene)?.cancel()
        }
        setState(
            scene,
            if (verifiedFile(scene) != null) AmbientDownloadState.Downloaded
            else AmbientDownloadState.NotDownloaded,
        )
    }

    fun remove(scene: AmbientScene) {
        synchronized(lock) {
            jobs.remove(scene)?.cancel()
        }
        File(directory, scene.filename).delete()
        setState(scene, AmbientDownloadState.NotDownloaded)
    }

    internal suspend fun fetchAndVerify(scene: AmbientScene) {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create ambient directory")
        }
        val part = File.createTempFile(scene.filename, ".part", directory)
        val target = File(directory, scene.filename)
        try {
            val redirectUrl = withConnection(scene.downloadUrl) { conn ->
                when (conn.responseCode) {
                    200 -> {
                        conn.inputStream.use { streamToPart(scene, it, part) }
                        null
                    }
                    302, 303, 307, 308 -> {
                        val location = conn.getHeaderField("Location")
                            ?.takeIf(AmbientScene::isAllowedRedirect)
                            ?: throw IOException("Disallowed redirect")
                        location
                    }
                    else -> scene.archiveFor(conn.responseCode) ?: throw IOException("Unexpected HTTP ${conn.responseCode}")
                }
            }
            if (redirectUrl != null) {
                coroutineContext.ensureActive()
                withConnection(redirectUrl) { conn ->
                    if (conn.responseCode != 200) throw IOException("Unexpected asset HTTP ${conn.responseCode}")
                    conn.inputStream.use { streamToPart(scene, it, part) }
                }
            }
            val job = coroutineContext[Job]
            synchronized(lock) {
                job?.ensureActive()
                if (!part.renameTo(target)) throw IOException("Cannot commit ambient video")
            }
        } catch (error: Throwable) {
            part.delete()
            throw error
        }
    }

    private suspend fun <T> withConnection(url: String, block: suspend (HttpURLConnection) -> T): T {
        val conn = openConnection(url)
        val handle = coroutineContext[Job]?.invokeOnCompletion {
            if (it != null) runCatching { conn.disconnect() }
        }
        return try {
            block(conn)
        } finally {
            handle?.dispose()
            runCatching { conn.disconnect() }
        }
    }

    private suspend fun streamToPart(scene: AmbientScene, input: java.io.InputStream, part: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var written = 0L
        var lastReported = 0L
        part.outputStream().use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                written += read
                if (written > scene.expectedBytes) throw IOException("Ambient file exceeds expected size")
                digest.update(buffer, 0, read)
                out.write(buffer, 0, read)
                if (written - lastReported >= 131_072L || written == scene.expectedBytes) {
                    lastReported = written
                    val job = coroutineContext[Job]
                    synchronized(lock) {
                        job?.ensureActive()
                        setState(scene, AmbientDownloadState.Downloading(written, scene.expectedBytes))
                    }
                }
            }
            out.fd.sync()
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (!scene.matchesDigest(written, hex)) throw IOException("Ambient checksum mismatch")
    }

    private fun setState(scene: AmbientScene, state: AmbientDownloadState) {
        _states.update { it + (scene to state) }
    }

    companion object {
        private fun defaultConnection(url: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 60_000
            }

        @Volatile private var instance: AmbientMediaStore? = null

        fun get(context: Context): AmbientMediaStore = instance ?: synchronized(this) {
            instance ?: AmbientMediaStore(File(context.applicationContext.noBackupFilesDir, "ambient"))
                .also { instance = it }
        }
    }
}
