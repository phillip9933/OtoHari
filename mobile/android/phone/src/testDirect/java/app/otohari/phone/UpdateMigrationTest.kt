package app.otohari.phone

import android.app.Application
import android.content.Context
import io.github.phillip9933.appupdater.AndroidUpdateChannel
import io.github.phillip9933.appupdater.UpdateManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UpdateMigrationTest {
    @Test fun newApkPrefixRetainsSettingsButDropsTheOldCachedOffer() {
        val context = RuntimeEnvironment.getApplication()
        val bootstrap = context.getSharedPreferences("io.github.phillip9933.appupdater.bootstrap", Context.MODE_PRIVATE)
        val prefs = context.getSharedPreferences("android_updates", Context.MODE_PRIVATE)
        bootstrap.edit().putInt("version", 1).putLong("host_version_code", 64)
            .putString("owner", "phillip9933").putString("repository", "OtoHari")
            .putString("tag_prefix", "android-v").putString("asset_prefix", "droppedneedle-android-")
            .putString("state_name", "android_updates").putString("legacy_asset_prefix", "droppedneedle-android-")
            .putStringSet("legacy_versions", emptySet()).apply()
        prefs.edit().putString("channel", "BETA").putBoolean("wifi", true).putBoolean("automatic", false)
            .putLong("checked", 1000).putString("release_tag", "android-v1.9.0")
            .putString("ready_tag", "android-v1.9.0").putString("ready_sha", "1".repeat(64)).apply()
        // Exercise the pinned SDK's migration. Don't initialize workers or fetch a feed.
        val state = UpdateManager.get(context, dnUpdateConfig).state.value
        assertEquals("otohari-android-", bootstrap.getString("asset_prefix", null))
        assertEquals(AndroidUpdateChannel.BETA, state.channel)
        assertFalse(state.automaticChecks)
        assertTrue(state.wifiDownload)
        assertNull(state.available)
        assertFalse(state.ready)
        assertNull(state.error)
        for (key in listOf("checked", "release_tag", "ready_tag", "ready_sha")) assertFalse(prefs.contains(key))
    }
}
