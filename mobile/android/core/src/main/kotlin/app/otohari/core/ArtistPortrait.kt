package app.otohari.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.InputStream
import java.security.MessageDigest

/** The artwork GET endpoint has no account write. Keep overrides separate from DN's cache. */
object ArtistPortrait {
    const val MAX_BYTES = 12 * 1024 * 1024
    const val SIDE = 1024

    fun valid(width: Int, height: Int) = width in 1..8192 && height in 1..8192 && width * height <= 20_000_000

    fun key(owner: String?, artist: Pin?, tile: String?): String? {
        if (owner.isNullOrBlank()) return null
        val local = artist?.takeIf { it.kind == Kind.Artist }
        val id = (local?.seed?.artist ?: tile?.takeIf { it.startsWith("artist:") }?.substringAfter(':'))
            ?.lowercase()?.takeIf { it.matches(mbid) }?.let { "mb:$it" }
            ?: local?.id?.takeIf { it.isNotBlank() }?.let { "local:$it" } ?: return null
        return MessageDigest.getInstance("SHA-256").digest("$owner\u0000$id".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun read(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && count <= MAX_BYTES - out.size())
            out.write(buffer, 0, count)
        }
        require(out.size() > 0)
        return out.toByteArray()
    }
}

/** Download groups may be named after an artist without actually identifying one. */
val Pick.savedArtist: Pin? get() {
    if (pin.kind != Kind.Artist || pin.id.startsWith("name:")) return null
    val id = pin.id.removePrefix("id:")
    if (id.isBlank()) return null
    val credit = tracks.firstOrNull { it.artistId == id && it.seed?.artist != null }
    return pin.copy(id = id, seed = pin.seed?.takeIf { it.artist != null } ?: credit?.seed)
}

/** Construct a public image request independently of the DN server and authentication headers. */
class PortraitLink private constructor(internal val request: Request) {
    companion object {
        internal fun parse(raw: String): PortraitLink? {
            if (raw.length > 4096 || !raw.startsWith("https://upload.wikimedia.org/") ||
                raw.any { it.isISOControl() || it == '\\' }) return null
            val url = raw.toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.host != "upload.wikimedia.org" || url.fragment != null) return null
            return PortraitLink(Request.Builder().url(url).get().build())
        }
    }
}
