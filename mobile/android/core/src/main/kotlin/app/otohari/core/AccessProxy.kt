package app.otohari.core

import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONObject

/** A service credential for the DN API only. Never install it as a general HTTP interceptor. */
internal class AccessProxy(private val base: HttpUrl, private val id: String, private val secret: String) {
    init {
        require(base.isHttps && base.username.isEmpty() && base.password.isEmpty() &&
            base.fragment == null && base.query == null && !ambiguous.containsMatchIn(base.encodedPath))
        require(id.matches(Regex("[!-~]{1,256}")) && secret.matches(Regex("[!-~]{1,512}")))
    }

    // The DN capability schema is outside /api/v3. Only this exact GET may
    // carry the proxy credentials. Never add a listener's session token.
    fun schema(): Request = Request.Builder().url(base.newBuilder().addPathSegment("openapi.json").build())
        .header("CF-Access-Client-Id", id).header("CF-Access-Client-Secret", secret).build()

    fun attach(request: Request): Request {
        val url = request.url
        if (!url.isHttps || url.host != base.host || url.port != base.port ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            !url.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/api/v3/") ||
            ambiguous.containsMatchIn(url.encodedPath)) return request
        return request.newBuilder().header("CF-Access-Client-Id", id)
            .header("CF-Access-Client-Secret", secret).build()
    }

    fun vaultRecord(): JSONObject = JSONObject().put("id", id).put("secret", secret)

    private companion object {
        val ambiguous = Regex("%(2e|2f|5c|25)", RegexOption.IGNORE_CASE)
    }
}
