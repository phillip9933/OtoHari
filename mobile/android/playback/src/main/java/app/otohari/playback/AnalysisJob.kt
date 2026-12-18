package app.otohari.playback

import java.io.IOException
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** One deadline across network and PCM work. Separate instances for fades and the visible timeline. */
internal class AnalysisJob(val report: ((WaveformProgress) -> Unit)? = null) {
    private val deadline = System.nanoTime() + 30_000_000_000L
    @Volatile private var cancelled = false
    @Volatile private var network: Call? = null

    @Throws(IOException::class)
    fun check() {
        if (cancelled || Thread.currentThread().isInterrupted || System.nanoTime() - deadline >= 0)
            throw IOException("Analysis cancelled.")
    }

    fun cancel() {
        cancelled = true
        network?.cancel()
    }

    @Throws(IOException::class)
    fun open(client: OkHttpClient, request: Request, range: String?): Response {
        check()
        val builder = request.newBuilder().header("Accept-Encoding", "identity")
        if (range != null) builder.header("Range", range)
        val call = client.newCall(builder.build())
        call.timeout().deadlineNanoTime(deadline)
        network = call
        check()
        return call.execute()
    }
}
