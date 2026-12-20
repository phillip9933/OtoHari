package app.otohari.core

import java.net.URI
import java.net.InetAddress
import java.net.Inet6Address
import java.net.Proxy
import java.io.IOException
import okhttp3.Interceptor

/** Only a listener editing the phone form can choose HTTP. QR, redirects and imports never do. */
object ServerAddress {
    const val DEFAULT = "https://"
    private val scheme = Regex("^https?://", RegexOption.IGNORE_CASE)

    fun edited(raw: String): String {
        val text = raw.trim()
        val first = scheme.find(text) ?: return text
        val rest = text.substring(first.value.length)
        // The entire URL may have been pasted after the prefilled scheme.
        return if (scheme.containsMatchIn(rest)) rest else text
    }

    fun switching(text: String, allowHttp: Boolean): String =
        (if (allowHttp) "http://" else DEFAULT) + edited(text).replaceFirst(scheme, "")

    fun resolved(raw: String): String {
        val value = edited(raw)
        return if ("://" in value) value else DEFAULT + value
    }

    private val localName = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.]local", RegexOption.IGNORE_CASE)

    // Direct explicitly permits mDNS names only. No arbitrary addresses or DNS suffixes.
    internal fun localHttp(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme.equals("http", true) && localName.matches(host) &&
            uri.rawAuthority == host + (if (uri.port < 0) "" else ":" + uri.port) &&
            (uri.port == -1 || uri.port in 1..65535) && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && !uri.rawPath.contains('%') &&
            uri.rawPath.split('/').none { it == "." || it == ".." }
    }

    internal fun privateAddress(ip: InetAddress): Boolean =
        ip.isSiteLocalAddress || ip is Inet6Address && (ip.address[0].toInt() and 0xfe) == 0xfc

    // Inspect the actual route before sending credentials or audio headers. Never trust just a DNS suffix.
    val localRoute = Interceptor { chain ->
        if (!chain.request().url.isHttps) {
            val route = chain.connection()?.route() ?: throw IOException("Missing local connection")
            val ip = route.socketAddress.address ?: throw IOException("Missing local address")
            if (!localName.matches(chain.request().url.host) || route.proxy.type() != Proxy.Type.DIRECT ||
                !privateAddress(ip))
                throw IOException("HTTP requires a local connection")
        }
        chain.proceed(chain.request())
    }
}
