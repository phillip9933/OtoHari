package app.otohari.listening

import app.otohari.core.AppLanguage
import app.otohari.core.LinkFailure
import android.graphics.Bitmap
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.runBlocking
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
class PhoneSignInTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val host = object : PhoneUpdateSettings {
        @androidx.compose.runtime.Composable override fun availableVersion(): String? = null
        @androidx.compose.runtime.Composable override fun UpdatePage(close: () -> Unit) {
            androidx.compose.material3.TextButton(onClick = close) { androidx.compose.material3.Text("Leave updates") }
        }
    }

    @Test fun directHttpContinueDistinguishesAddressErrorsWithoutContactingServer() {
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                PairDevice("Phone", false, "otohari", { error("Browser") }, updateHost = host) { error("Login") }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val toggle = ui.onNodeWithText("Allow unencrypted HTTP")
        toggle.performScrollTo().performClick()
        field.performTextReplacement("http://100.86.1.18:8688")
        ui.onNodeWithText("Continue").performScrollTo().performClick()
        ui.onNodeWithText("Use HTTPS for this host", substring = true).assertExists()
        toggle.assertIsOn()
        field.performTextReplacement("http://192.168.1.018:8688")
        ui.onNodeWithText("Continue").performScrollTo().performClick()
        ui.onNodeWithText("without leading zeros", substring = true).assertExists()
        ui.onNodeWithText("Use HTTPS for this host", substring = true).assertDoesNotExist()
        field.performTextReplacement("http://192.168.1.18:8688")
        ui.onNodeWithText("without leading zeros", substring = true).assertDoesNotExist()
        toggle.assertIsOn()
    }

    @Test fun httpConnectionFailureUsesTheSelectedProtocolAndKeepsSpecificErrors() {
        val error = pairingError(java.io.IOException("private details"), true, AppLanguage.en)
        check("over HTTP." in error && "HTTPS" !in error && "private details" !in error)
        check("HTTPS" in pairingError(java.io.IOException(), false, AppLanguage.en))
        check(pairingError(LinkFailure("Existing message"), true, AppLanguage.en) == "Existing message")
    }

    @Test fun directUpdatesAndLocalNetworkAreAvailableBeforeSignInOnlyOnDirectPhone() {
        check(directOptions(true, true, host) == null)
        check(directOptions(false, false, host) == null)
        check(directOptions(false, true, null) == null)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                PairDevice("Phone", false, "otohari", { error("Browser") }, updateHost = host) { error("Login") }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.assertTextContains("https://")
        field.performTextReplacement("https://http://music.local:8080/dn")
        field.assertTextContains("http://music.local:8080/dn")
        ui.onNodeWithText("Allow unencrypted HTTP").assertIsOff()
        ui.onNodeWithText("Continue").performScrollTo().performClick()
        ui.onNodeWithText("Turn on unencrypted HTTP", substring = true).assertExists()
        ui.onNodeWithText("Allow unencrypted HTTP").performScrollTo().performClick()
        ui.onNodeWithText("Anyone on this network", substring = true).assertExists()
        ui.onNodeWithText("Allow unencrypted HTTP").performClick()
        field.assertTextContains("https://music.local:8080/dn")
        ui.onNodeWithText("App updates").performScrollTo().performClick()
        ui.onNodeWithText("Leave updates").performClick()
        field.assertTextContains("https://music.local:8080/dn")
    }

    private val opened = mutableListOf<String?>()
    private var scanned = "https://music.example/dn"
    private val results = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                          input: I, options: androidx.core.app.ActivityOptionsCompat?) {
                if (input is Intent && input.action == Intent.ACTION_VIEW) {
                    opened.add(input.dataString)
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                } else {
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra(Intent.EXTRA_TEXT, scanned))
                }
            }
        }
    }

    @Test fun scanOnlyPrefillsAddressAndDoesNotReplaceItWithATvCode() {
        val server = JourneyServer()
        ui.setContent {
            CompositionLocalProvider(LocalServerScanner provides ComponentActivity::class.java,
                LocalActivityResultRegistryOwner provides results) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    PairDevice("Phone", false, "otohari", { error("Browser") }, clientFor = { address, id ->
                        require(address == "https://music.example/dn")
                        server.client(id)
                    }) { error("Login") }
                }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        ui.onNodeWithText("Scan server QR code").performClick()
        input.assertTextContains(scanned)
        ui.onNodeWithText("Continue").assertIsDisplayed()
        capture("scanned")
        scanned += "/connect/device#code=ABC-234"
        ui.onNodeWithText("Scan server QR code").performClick()
        input.assertTextContains("https://music.example/dn")
        ui.onNodeWithText("Scan the HTTPS", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Continue").performClick()
        ui.onNodeWithText("Sign in with a code").assertIsDisplayed()
        ui.onNodeWithText("Sign in through your browser and approve this device.").assertIsDisplayed()
        ui.onNodeWithText("SSO", substring = true).assertDoesNotExist()
        check(server.exchanges.get() == 0)
    }

    @Test fun scanTvRequiresExplicitAllowAndOffersBrowserForRestrictedSignIn() {
        val server = JourneyServer()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        ui.setContent {
            CompositionLocalProvider(LocalServerScanner provides ComponentActivity::class.java,
                LocalActivityResultRegistryOwner provides results) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    val browser = DeviceReviewBrowser { page, target ->
                        check(page == "https://music.example/dn/connect/device")
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target))
                    }
                    AccountAccess(account, false, { error("Expired") }, browser) {}
                }
            }
        }
        val scanner = ui.onNodeWithText("Scan TV QR code")
        scanned = "https://other.example/dn/connect/device#code=ABC-234"
        scanner.performClick()
        ui.onNodeWithText("Scan the TV approval QR", substring = true).assertIsDisplayed()
        scanned = "https://music.example/dn/connect/device#code=ABC-234"
        scanner.performClick()
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        ui.onNodeWithText("Lounge").assertIsDisplayed()
        ui.onNodeWithText("This replaces an existing sign-in.").assertIsDisplayed()
        check(server.deviceDecisions.isEmpty())
        capture("tv-approval", dialog = true)
        ui.runOnIdle {
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        ui.onNodeWithText("Allow").assertDoesNotExist()
        check(server.deviceDecisions.isEmpty() && opened.isEmpty())
        scanner.performClick()
        ui.onNodeWithText("Allow").performClick()
        ui.onNodeWithText("Approved.", substring = true).assertIsDisplayed()
        check(server.deviceDecisions.single().contains("\"approved\":true"))
        server.restrictedApproval = true
        scanner.performClick()
        ui.onNodeWithText("Continue in browser").assertIsDisplayed()
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        ui.onNodeWithText("https://music.example/dn").assertIsDisplayed()
        capture("tv-review", dialog = true)
        ui.onNodeWithText("Cancel").performClick()
        check(opened.isEmpty() && server.deviceDecisions.size == 1)
        val reads = server.sessionReads.get()
        scanner.performClick()
        ui.onNodeWithText("Continue in browser").performClick()
        ui.waitUntil(5_000) { server.sessionReads.get() > reads }
        check(opened == listOf(scanned))
        ui.onNodeWithText("Approved.", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Enter code in browser").performClick()
        ui.waitForIdle()
        check(opened == listOf(scanned, scanned.substringBefore("#")))
        check(server.deviceDecisions.size == 1)
    }

    private val nearbyQR = "OTOHARI-TV1:192.168.1.11:54321:" + "01".repeat(32)
    private class Setup : TVSetup {
        val receiveAddress = kotlinx.coroutines.CompletableDeferred<String>()
        val code = kotlinx.coroutines.CompletableDeferred<String>()
        var sent = ""
        override suspend fun receive(context: android.content.Context, show: suspend (String) -> Unit,
                                     review: suspend (String) -> String) {
            show("OTOHARI-TV1:192.168.1.11:54321:" + "01".repeat(32))
            code.complete(review(receiveAddress.await()))
        }
        override suspend fun send(context: android.content.Context, tv: app.otohari.core.NearbyTV, address: String): String {
            sent = address
            return "$address/connect/device#code=ABC-234"
        }
    }

    @Test fun nearbyPhoneSharesAddressOnlyAfterConfirmationAndStillRequiresAllow() {
        val server = JourneyServer()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val setup = Setup()
        ui.setContent {
            CompositionLocalProvider(LocalServerScanner provides ComponentActivity::class.java,
                LocalActivityResultRegistryOwner provides results, LocalTVSetup provides setup) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    AccountAccess(account, false, { error("Expired") }) {}
                }
            }
        }
        scanned = nearbyQR
        val scanner = ui.onNodeWithText("Scan TV QR code")
        scanner.performClick()
        ui.onNodeWithText("Cancel").performClick()
        check(setup.sent.isEmpty())
        scanner.performClick()
        ui.onNodeWithText("Send address").performClick()
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        check(setup.sent == "https://music.example/dn" && server.deviceDecisions.isEmpty())
        ui.onNodeWithText("Deny").performClick()
        ui.onNodeWithText("Sign-in denied.").assertIsDisplayed()
        check(!org.json.JSONObject(server.deviceDecisions.single()).getBoolean("approved"))
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun nearbyTVReceivesServerBeforeGrantAndHandsOnlyPublicCodeBack() {
        val server = JourneyServer()
        val wait = kotlinx.coroutines.CompletableDeferred<Unit>()
        server.approval = wait
        val setup = Setup()
        var clientCreated = false
        ui.setContent {
            CompositionLocalProvider(LocalTVSetup provides setup) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    // Match the TV safe area in ListeningActivity.
                    Column(Modifier.fillMaxSize().padding(horizontal = 42.dp, vertical = 26.dp)) {
                        PairDevice("Lounge", true, "otohari-tv", { error("Browser") }, clientFor = { address, id ->
                            require(address == "https://music.example/dn" && id == "otohari-tv")
                            clientCreated = true
                            server.client(id)
                        }) { error("Login") }
                    }
                }
            }
        }
        ui.onNodeWithContentDescription("Set up with phone").assertIsDisplayed()
        ui.onNodeWithText("Devices & services → Scan TV QR code", substring = true).assertIsDisplayed()
        capture("tv-setup")
        ui.runOnIdle { setup.receiveAddress.complete("https://music.example/dn") }
        ui.onNodeWithText("Connect to this server?").assertIsDisplayed()
        check(!clientCreated && !setup.code.isCompleted)
        ui.onNode(hasText("This TV stays signed in until you sign out.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("Continue") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        ui.onNodeWithText("Devices & services → Scan TV QR code", substring = true).assertIsDisplayed()
        check(clientCreated && setup.code.isCompleted && runBlocking { setup.code.await() } == "ABC-234")
        check(server.exchanges.get() == 0)
        ui.onNodeWithText("Cancel").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("https://music.example/dn")
    }

    @Test fun mixedServerDoesNotIssueACodeWhileChoosingAnotherMethod() {
        val server = JourneyServer().apply {
            signInProviders = """{"device_authorization":true,"plex":true,"local":true,"oidc":true}"""
        }
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    PairDevice("Phone", false, "otohari", { error("Unexpected browser") },
                        clientFor = { address, id -> require(address == "https://music.example/dn"); server.client(id) }
                    ) { error("Unexpected login") }
                }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("https://music.example/dn")
        capture("address")
        input.performImeAction()
        ui.onNodeWithText("Sign in with a code").assertIsDisplayed()
        ui.onNodeWithText("Use a password").assertDoesNotExist()
        ui.onNodeWithText("You can use SSO in your browser, then approve this device.").assertIsDisplayed()
        capture("choices")
        ui.onNodeWithText("Other sign-in methods").performClick()
        ui.onNodeWithText("Continue in browser").assertDoesNotExist()
        ui.onNodeWithText("Continue with Plex").assertIsDisplayed()
        ui.onNodeWithText("Use a device token").assertIsDisplayed()
        capture("expanded")
        ui.onNodeWithText("Use a password").performClick()
        ui.onNodeWithText("Username").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Change server").performScrollTo().performClick()
        input.assertTextContains("https://music.example/dn")
        check(server.exchanges.get() == 0)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val directory = System.getenv("OTOHARI_LOGIN_CAPTURE") ?: return
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val view = if (dialog) {
                requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView)
            } else ui.activity.findViewById<android.view.View>(android.R.id.content)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
