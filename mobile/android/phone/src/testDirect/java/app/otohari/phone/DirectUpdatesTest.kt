package app.otohari.phone

import io.github.phillip9933.appupdater.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DirectUpdatesTest {
    private val tag = "android-v2.1.0"
    private val release = AndroidUpdateRelease(tag, "", "otohari-android-2.1.0.apk", "https://example.invalid",
        1024L, "d".repeat(64), null)
    private val ready = UpdateState(available = release, ready = true)
    private var current = ready
    private var permission = true
    private val window = InstallWindow()

    @Test fun followsReleaseAndPreferenceIdentityWithoutConfusingPlayOrIOS() {
        assertEquals("phillip9933", dnUpdateConfig.owner)
        assertEquals("OtoHari", dnUpdateConfig.repository)
        assertEquals("android_updates", dnUpdateConfig.stateName)
        assertEquals(release.assetName, dnUpdateConfig.assetName(tag))
        assertEquals("otohari-android-2.1.0-beta.1.apk", dnUpdateConfig.assetName(tag + "-beta.1"))
        assertNull(dnUpdateConfig.assetName("ios-v2.1.0"))
        assertNull(ready.reminder())
        assertEquals("2.1.0", ready.copy(offer = true).reminder())
        assertNull(ready.copy(offer = true, available = null).reminder())
        assertThrows(UpdateFailure::class.java) { ready.reviewed("android-v2.0.0") }
    }

    private fun blocked(during: () -> Unit = {}) {
        assertThrows(UpdateFailure::class.java) {
            runBlocking { window.prepare(tag, { current }, { permission }) { during(); Unit } }
        }
    }

    @Test fun staleOrUnverifiedReleaseNeverReachesVerifier() {
        blocked { fail("screen closed") }
        window.enter()
        for (state in listOf(ready.copy(ready = false), ready.copy(downloading = true), ready.copy(checking = true),
            ready.copy(available = release.copy(tag = "android-v2.1.1")))) {
            current = state
            blocked { fail("stale state") }
        }
        current = ready
        permission = false
        blocked { fail("missing permission") }
    }

    @Test fun installChecksScreenPermissionAndAssetAgainAfterVerification() {
        window.enter()
        blocked { window.leave(); window.enter() }
        blocked { permission = false }
        permission = true
        blocked { current = ready.copy(ready = false) }
        current = ready
        blocked { current = ready.copy(available = release.copy(sha256 = "a".repeat(64))) }
        current = ready
        assertThrows(UpdateFailure::class.java) {
            runBlocking { window.prepare<String>(tag, { current }, { permission }) { null } }
        }
        val result = runBlocking {
            window.prepare(tag, { current }, { permission }) {
                blocked { fail("double tap") }
                "installer"
            }
        }
        assertEquals("installer", result)
    }
}
