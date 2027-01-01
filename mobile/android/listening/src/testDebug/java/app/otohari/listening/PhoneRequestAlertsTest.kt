package app.otohari.listening

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.RequestLane
import app.otohari.core.RequestNews
import app.otohari.core.RequestWatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
class PhoneRequestAlertsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = JourneyServer()
    private val account = runBlocking { server.client("otohari").link("Phone") {} }
    private val app get() = ui.activity.application
    private val prefs get() = app.getSharedPreferences("request-alerts", Context.MODE_PRIVATE)
    private val notices get() = app.getSystemService(NotificationManager::class.java)!!
    private fun response(item: Boolean = false) {
        val row = if (item) """{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","request_kind":"album",
            "requested_at":200,"user_id":"me","status":"imported","album_title":"Private"}""" else ""
        server.artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"me","role":"user"}""",
            "/dn/api/v3/requests/active" to """{"items":[]}""",
            "/dn/api/v3/requests/history" to """{"page":1,"total_pages":1,"items":[$row]}"""
        )
    }

    @Test fun switchIsUnavailableOnPlayAndPermissionPrecedesOptIn() {
        var scheduled = false
        val monitor = RequestAlertMonitor(app, saved = { account }, schedule = { scheduled = it; true })
        val restricted = mutableStateOf(true)
        ui.setContent {
            val policy: (() -> String)? = if (restricted.value) ({ "Play" }) else null
            CompositionLocalProvider(LocalPlayPolicy provides policy, LocalTelevision provides false) {
                MaterialTheme { RequestAlertSwitch(account, monitor) }
            }
        }
        ui.onNodeWithContentDescription("Request alerts").assertDoesNotExist()
        restricted.value = false
        ui.onNodeWithContentDescription("Request alerts").assertIsOff().performClick()
        ui.waitForIdle()
        assertEquals(Manifest.permission.POST_NOTIFICATIONS,
            shadowOf(ui.activity).lastRequestedPermission.requestedPermissions.single())
        assertFalse(scheduled)
        assertFalse(prefs.contains("watch"))
    }

    @Test fun initialFailureAndScheduleFailureStayOffWithRetry() {
        val saved = prefs
        var accept = false
        var committedAtSchedule = false
        val monitor = RequestAlertMonitor(app, saved = { account }, ready = { true }, schedule = { enable ->
            if (enable) committedAtSchedule = RequestWatch.read(saved.getString("watch", null)) != null
            accept
        })
        response()
        server.artistCapture = server.artistCapture + ("/dn/api/v3/requests/history" to "{}")
        fun start() = runBlocking { requireNotNull(monitor.start(account.offlineScope)).join() }
        start()
        assertFalse(committedAtSchedule)
        assertEquals(RequestAlertState.Failed, monitor.state.value)
        response()
        start()
        assertTrue(committedAtSchedule)
        assertFalse(saved.contains("watch"))
        assertEquals(RequestAlertState.Failed, monitor.state.value)
        accept = true
        start()
        assertEquals(RequestAlertState.Enabled, monitor.state.value)
        monitor.stop()
        assertFalse(saved.contains("watch"))
    }

    @Test fun savedBaselineSurvivesOfflineModeAndFailedDelivery() = runBlocking {
        response()
        val first = RequestAlertMonitor(app, saved = { account }, ready = { true }, schedule = { true })
        requireNotNull(first.start(account.offlineScope)).join()
        var attempts = 0
        val next = RequestAlertMonitor(app, saved = { account }, ready = { true }, schedule = { true },
            post = { news, review ->
                if (!review && news.arrived.isNotEmpty()) ++attempts > 1 else true
            })
        response(true)
        account.offlineOnly = true
        next.poll()
        assertEquals(0, attempts)
        account.offlineOnly = false
        next.poll()
        assertEquals(1, attempts)
        next.poll()
        next.poll()
        assertEquals(2, attempts)
    }

    @Test fun revokedPermissionCannotAdvanceOrPostAndSignOutCancelsStaleWork() = runBlocking {
        response()
        var loads = 0
        var allow = true
        var signOut = false
        var posts = 0
        val monitor = RequestAlertMonitor(app, saved = {
            loads++
            if (signOut && loads % 2 == 0) null else account
        }, ready = { allow }, schedule = { true }, post = { _, _ -> posts++; true })
        requireNotNull(monitor.start(account.offlineScope)).join()
        response(true)
        signOut = true
        monitor.poll()
        assertEquals(0, posts)
        assertEquals(RequestAlertState.Off, monitor.state.value)
        assertFalse(prefs.contains("watch"))
        signOut = false
        requireNotNull(monitor.start(account.offlineScope)).join()
        allow = false
        monitor.poll()
        assertEquals(0, posts)
        assertEquals(RequestAlertState.Blocked, monitor.state.value)
    }

    @Test fun changedViewerDisablesOldWatchButTemporaryProfileFailureDoesNot() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        response()
        var scheduled = false
        val delivery = RequestAlertDelivery(app)
        val monitor = RequestAlertMonitor(app, saved = { account }, delivery = delivery, schedule = { scheduled = it; true })
        requireNotNull(monitor.start(account.offlineScope)).join()
        val original = requireNotNull(prefs.getString("watch", null))
        assertTrue(delivery.post(RequestNews(arrived = listOf("Private")), false))
        response(true)
        server.artistCapture = server.artistCapture + ("/dn/api/v3/me" to "{}")
        monitor.poll()
        assertTrue(scheduled)
        assertEquals(original, prefs.getString("watch", null))
        assertEquals(1, shadowOf(notices).size())
        server.artistCapture = server.artistCapture + ("/dn/api/v3/me" to """{"id":"another","role":"user"}""")
        monitor.poll()
        assertEquals(RequestAlertState.Off, monitor.state.value)
        assertFalse(scheduled)
        assertFalse(prefs.contains("watch"))
        assertEquals(0, shadowOf(notices).size())
    }

    @Test fun losingReviewAccessClearsOnlyTheApprovalNotice() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        response()
        server.artistCapture = server.artistCapture + mapOf(
            "/dn/api/v3/me" to """{"id":"me","role":"admin"}""",
            "/dn/api/v3/requests/approvals" to """{"items":[]}""",
            "/dn/api/v3/requests/approvals/batches" to """{"cards":[],"library_adds":[]}"""
        )
        val delivery = RequestAlertDelivery(app)
        val monitor = RequestAlertMonitor(app, saved = { account }, delivery = delivery, schedule = { true })
        requireNotNull(monitor.start(account.offlineScope)).join()
        assertEquals(RequestAlertState.Enabled, monitor.state.value)
        assertTrue(delivery.post(RequestNews(approvals = 1), true))
        assertTrue(delivery.post(RequestNews(declined = listOf("Private")), false))
        response(true)
        monitor.poll()
        assertEquals(RequestAlertState.Enabled, monitor.state.value)
        val shadow = shadowOf(notices)
        assertNull(shadow.getNotification(RequestAlertDelivery.REVIEW))
        val notice = requireNotNull(shadow.getNotification(RequestAlertDelivery.PERSONAL))
        assertEquals("1 ready · 1 declined", notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        monitor.stop()
    }

    @Test fun separateUnreadLanesPreserveCountsAndRouteToTheirOwnScreens() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val delivery = RequestAlertDelivery(app)
        val shadow = shadowOf(notices)
        val news = RequestNews(arrived = listOf("Private album"), approvals = 1)
        assertTrue(delivery.post(news, false))
        assertTrue(delivery.post(news, true))
        assertTrue(delivery.post(RequestNews(declined = listOf("Other album")), false))
        assertEquals(2, shadow.size())
        val personal = shadow.getNotification(RequestAlertDelivery.PERSONAL)!!
        assertEquals(Notification.VISIBILITY_PRIVATE, personal.visibility)
        assertEquals("1 ready · 1 declined", personal.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val tap = shadowOf(personal.contentIntent).savedIntent
        val review = shadowOf(shadow.getNotification(RequestAlertDelivery.REVIEW)!!.contentIntent).savedIntent
        val launches = PlaylistLaunch()
        assertFalse(launches.receive(app, Intent(tap).setComponent(null)))
        assertTrue(launches.receive(app, tap))
        assertEquals(RequestLane.History, launches.requestLane)
        assertTrue(launches.receive(app, review))
        assertEquals(RequestLane.Approvals, launches.requestLane)
        delivery.clear()
        assertEquals(0, shadow.size())
    }

    @Test fun blockedChannelAndRevocationPreventDelivery() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val delivery = RequestAlertDelivery(app)
        notices.createNotificationChannel(NotificationChannel(RequestAlertDelivery.CHANNEL, "Requests", NotificationManager.IMPORTANCE_NONE))
        assertFalse(delivery.ready())
        assertFalse(delivery.post(RequestNews(approvals = 1), true))
        assertEquals(0, shadowOf(notices).size())
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(delivery.permission)
    }

    @Test fun boundedSystemScheduleUsesNoAccountData() {
        val delivery = RequestAlertDelivery(app)
        assertTrue(delivery.schedule(true))
        val scheduler = app.getSystemService(JobScheduler::class.java)!!
        val job = requireNotNull(scheduler.getPendingJob(RequestAlertDelivery.JOB))
        assertTrue(job.isPeriodic)
        assertTrue(job.isPersisted)
        assertEquals(900_000L, job.intervalMillis)
        assertEquals(0, job.extras.size())
        assertTrue(delivery.schedule(false))
        assertNull(scheduler.getPendingJob(RequestAlertDelivery.JOB))
    }
}
