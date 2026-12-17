package app.otohari.phone

import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import android.content.Intent
import app.otohari.core.ServerQr
import app.otohari.listening.DeviceReviewBrowser
import androidx.core.net.toUri
import app.otohari.core.LinkFailure
import app.otohari.listening.ListeningActivity
import kotlinx.coroutines.CompletableDeferred

// Only the phone's browser sees its own cookies. Never pass DN credentials, proxy
// headers or a device token. A generic VIEW handler gets the manual entry page only.
internal fun approvalIntent(page: String, target: String, provider: String?): Intent? {
    val server = page.removeSuffix("/connect/device")
    if (server == page || ServerQr.address(server) != server) return null
    val url = if (target == page) page else ServerQr.approval(target, page) ?: return null
    if (provider.isNullOrBlank()) return Intent(Intent.ACTION_VIEW, page.toUri())
    return CustomTabsIntent.Builder().setShowTitle(true)
        .setShareState(CustomTabsIntent.SHARE_STATE_OFF).build().intent.apply {
            setPackage(provider)
            // Leave all request headers to the browser, including the locale.
            removeExtra(android.provider.Browser.EXTRA_HEADERS)
            data = url.toUri()
        }
}

open class MainActivity : ListeningActivity(television = false), DeviceReviewBrowser {
    override fun reviewIntent(page: String, target: String): Intent? =
        approvalIntent(page, target, CustomTabsClient.getPackageName(this, emptyList()))

    override val playPolicy: (() -> String)? = if (BuildConfig.PLAY_DISTRIBUTION) {
        { assets.open("PRIVACY-PLAY.md").bufferedReader().use { it.readText() } }
    } else null
    override val serverScanner get() = ServerScannerActivity::class.java
    private var pending: CompletableDeferred<String?>? = null
    private val browser = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        val reply = if (result.resultCode == AuthTabIntent.RESULT_OK) result.resultUri?.toString() else null
        pending?.complete(reply)
    }

    // Auth Tabs return the result to this launch. Don't register a device-wide handler
    // for the shipping app's scheme or fall back to a browser that would dispatch one.
    override suspend fun authorizeBrowser(address: String): String? {
        val provider = CustomTabsClient.getPackageName(this, emptyList())
        if (provider == null || !CustomTabsClient.isAuthTabSupported(this, provider))
            throw LinkFailure("Choose a default browser with Auth Tab support, or use a different sign-in method.")
        check(pending == null)
        val result = CompletableDeferred<String?>()
        pending = result
        try {
            val tab = AuthTabIntent.Builder().build()
            tab.intent.setPackage(provider)
            tab.launch(browser, address.toUri(), "app.droppedneedle.mobile")
            return result.await()
        } finally {
            pending = null
            result.cancel()
        }
    }
}
