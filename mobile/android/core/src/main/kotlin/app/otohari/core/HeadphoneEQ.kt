package app.otohari.core

import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** AutoEq's recommended results. Device labels and search text never enter a URL. */
class HeadphoneModel private constructor(val name: String, val source: String, private val rig: String) {
    private val key = normalize(name)
    internal val url get() = base.newBuilder().addPathSegment(source).addPathSegment(rig)
        .addPathSegment(name).addPathSegment("$name FixedBandEQ.txt").build()

    suspend fun download(): HeadphoneEQ = HeadphoneEQ(name, ParametricEQ.importAPO(fetch(url, 16_384)))

    companion object {
        private val base = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/".toHttpUrl()
        private val http by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()
        }
        private fun normalize(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
        private fun part(encoded: String): String? {
            val v = runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
            return v.takeIf { it.length in 1..128 && it != "." && it != ".." && it.none { c ->
                c.isISOControl() || c in "/\\?#%" || c == '\uFFFD'
            } }
        }

        internal fun parse(index: String): List<HeadphoneModel> = index.lineSequence().mapNotNull { line ->
            if (line.length !in 10..768 || !line.startsWith("- [") || !line.endsWith(')')) return@mapNotNull null
            val end = line.indexOf("](./")
            if (end < 4) return@mapNotNull null
            val path = line.substring(end + 4, line.length - 1).split('/')
            if (path.size != 3) return@mapNotNull null
            val name = part(path[2]) ?: return@mapNotNull null
            if (name != line.substring(3, end)) return@mapNotNull null
            HeadphoneModel(name, part(path[0]) ?: return@mapNotNull null, part(path[1]) ?: return@mapNotNull null)
        }.distinctBy { it.name }.take(12_000).toList()

        fun search(models: List<HeadphoneModel>, query: String): List<HeadphoneModel> {
            val needle = normalize(query.take(128))
            if (needle.length < 2) return emptyList()
            val matches = models.filter { needle in it.key }
            return matches.sortedBy { when {
                it.key == needle -> 0
                it.key.endsWith(needle) -> 1
                else -> 2
            } }.take(30)
        }

        suspend fun catalog(): List<HeadphoneModel> = withContext(Dispatchers.Default) {
            parse(fetch(requireNotNull(base.resolve("README.md")), 1_048_576)).also { require(it.isNotEmpty()) }
        }

        private suspend fun fetch(url: okhttp3.HttpUrl, limit: Long): String = suspendCancellableCoroutine { continuation ->
            val call = http.newCall(Request.Builder().url(url).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            val body = it.body ?: throw IOException()
                            require(it.code == 200 && body.contentLength() <= limit && !body.source().request(limit + 1))
                            body.string()
                        }
                    })
                }
            })
        }
    }
}

/** Keep preamp, centre frequencies, Q and fractional dB intact. Reject partial or mismatched profiles. */
data class HeadphoneEQ(val model: String, val profile: ParametricEQ) {
    init {
        require(model.isNotBlank() && model.length <= 128 && model.none(Char::isISOControl))
        require(profile.preampDB <= 0 && profile.bands.size == SoundSettings.bands.size)
        profile.bands.forEachIndexed { i, b ->
            require(b.enabled && b.number == i + 1 && b.hz == SoundSettings.bands[i].toDouble())
        }
    }
}
