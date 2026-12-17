package app.droppedneedle.mobile

import app.otohari.playback.SpeakerMedia
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request

/** CastRelay probes with HEAD before exposing the single receiver URL. Bind all subsequent
 * range reads to the same representation, even if a download finishes during playback. */
internal class SpeakerSource(private val http: OkHttpClient, private val media: SpeakerMedia?) : CastRelay.Source {
    @Volatile private var chosen: CastRelay.Source? = null
    @Volatile var report: app.otohari.playback.StreamInfo? = null
        private set

    override fun open(range: String?, head: Boolean): CastRelay.Media {
        chosen?.let { return it.open(range, head) }
        val track = media ?: throw IOException("Missing library song")
        if (!head || range != null) throw IOException("Unpublished song")
        val saved = track.downloaded()
        val file = saved?.file
        var source = if (file == null) server(track.selected) else CastRelay.fromFile(file, CastRelay.audioType(file))
        var probe = source.open(null, true)
        val declined = file == null && probe.status == 409 && track.selected.url != track.original.url
        if (declined) {
            probe.close()
            source = server(track.original)
            probe = source.open(null, true)
        }
        if (probe.status in 200..299 && probe.audio()) {
            // A relay HEAD only selects a representation. Report the actual receiver read.
            val bound = source
            chosen = CastRelay.Source { bytes, metadata ->
                bound.open(bytes, metadata).also { response ->
                    if (!metadata && response.status in 200..299 && response.audio()) {
                        report = track.report(response.mime, saved, declined, response.acceptRanges)
                    }
                }
            }
        }
        return probe
    }

    private fun server(request: Request): CastRelay.Source {
        val authorization = request.header("Authorization")
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length <= 7)
            throw IOException("Missing session")
        // CastRelay rebuilds the upstream HEAD/range requests. Keep the service
        // token on this one origin request, away from the renderer and relay URL.
        val upstream = http.newBuilder().followRedirects(false).followSslRedirects(false)
        val id = request.header("CF-Access-Client-Id")
        val secret = request.header("CF-Access-Client-Secret")
        if (id != null && secret != null) upstream.interceptors().add(0) { chain ->
            val call = chain.request()
            if (!call.url.isHttps || call.url != request.url) throw IOException("Unexpected stream address")
            chain.proceed(call.newBuilder().header("CF-Access-Client-Id", id)
                .header("CF-Access-Client-Secret", secret).build())
        }
        return CastRelay.fromDn(upstream.build(), request.url.toString(), authorization.substring(7))
    }
}
