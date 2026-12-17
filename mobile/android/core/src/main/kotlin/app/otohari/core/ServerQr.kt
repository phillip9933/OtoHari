package app.otohari.core

import java.net.URI

/** A server address is public configuration, never an access token or permission to connect. */
object ServerQr {
    private val code = Regex("[A-Z2-9]{3}-?[A-Z2-9]{3}")

    fun address(text: String): String? {
        if (text.length !in 9..1024 || text.any { it.code !in 33..126 || it in "\\%@" }) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null || uri.rawAuthority.endsWith(":") ||
            uri.port == 0 || uri.port > 65535) return null
        val path = uri.rawPath.trimEnd('/')
        if (path.endsWith("/connect/device") || path.split('/').any { it == "." || it == ".." }) return null
        return runCatching { DroppedNeedle(text, "otohari").serverAddress.trimEnd('/') }.getOrNull()
    }

    // Always construct the destination from the signed-in server, including the proxy base path.
    fun approval(text: String, page: String): String? {
        val prefix = "$page#code="
        if (!text.startsWith(prefix)) return null
        return text.removePrefix(prefix).takeIf(code::matches)?.let { prefix + it }
    }
}
