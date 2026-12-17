package app.otohari.phone

import android.app.Application
import android.content.Intent
import android.provider.Browser
import androidx.browser.customtabs.CustomTabsIntent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceApprovalBrowserTest {
    private val page = "https://music.example:8443/sub/dn/connect/device"
    private val url = "$page#code=ABC-234"

    @Test fun matchingTVLinkUsesBrowserTabWithoutPhoneCredentials() {
        for (target in listOf(page, url)) {
            val intent = requireNotNull(approvalIntent(page, target, "test.browser"))
            assertEquals("test.browser", intent.`package`)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(target, intent.dataString)
            assertTrue(intent.hasExtra(CustomTabsIntent.EXTRA_SESSION))
            assertEquals(CustomTabsIntent.SHARE_STATE_OFF, intent.getIntExtra(CustomTabsIntent.EXTRA_SHARE_STATE, -1))
            assertFalse(intent.hasExtra(Browser.EXTRA_HEADERS))
            assertNull(intent.data?.query)
            assertNull(intent.data?.userInfo)
        }
    }

    @Test fun genericHandlersNeverReceiveTheCodeAndUnexpectedTargetsAreRejected() {
        assertEquals(page, approvalIntent(page, url, null)?.dataString)
        for (target in listOf(url.replace("example", "other"), url.replace("/sub", ""),
            "$url&next=evil", page + "?token=test", url + "#code=DEF-456")) {
            assertNull(approvalIntent(page, target, "test.browser"))
            assertNull(approvalIntent(page, target, null))
        }
        for (bad in listOf(page.replace("https", "http"), page.replace("music", "secret@music"),
            page + "?next=test", page.replace("/sub/", "/../"))) assertNull(approvalIntent(bad, bad, "test.browser"))
    }
}
