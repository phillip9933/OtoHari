package app.otohari.core

import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl

/** A single invocation owns its verifier. No callback or credential is saved to disk. */
internal class BrowserLogin(server: String, client: String, name: String) {
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    private fun nonce() = codec.encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private val verifier = nonce()
    private val state = nonce()
    private val redirect = "app.droppedneedle.mobile://connect"
    val address = server.toHttpUrl().newBuilder().addPathSegment("connect")
        .addQueryParameter("response_type", "code")
        .addQueryParameter("client_id", client)
        .addQueryParameter("redirect_uri", redirect)
        .addQueryParameter("state", state)
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("code_challenge", codec.encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        .addQueryParameter("name", name)
        .build().toString()

    fun exchange(callback: String): Map<String, String> {
        // DN returns two URL-safe values. Reject fragments, extra/duplicate keys and alternate authorities.
        fun invalid(): Nothing = throw LinkFailure("The browser reply didn’t match this sign-in. Try again.")
        if (callback.length > 2048 || !callback.startsWith("$redirect?")) invalid()
        val parts = callback.substringAfter('?').split('&')
        if (parts.size != 2 || "state=$state" !in parts) invalid()
        val result = parts.firstOrNull { it != "state=$state" } ?: invalid()
        if (result == "error=access_denied") throw LinkFailure("Sign-in was declined.")
        if (!result.matches(Regex("code=[A-Za-z0-9_-]{43}"))) invalid()
        return mapOf("grant_type" to "authorization_code", "redirect_uri" to redirect,
            "code_verifier" to verifier, "code" to result.substringAfter('='))
    }
}
