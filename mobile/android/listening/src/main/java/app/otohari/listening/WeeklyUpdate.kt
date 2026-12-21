package app.otohari.listening

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.otohari.core.*
import kotlinx.coroutines.ensureActive

/** The owning screen retains the check budget across sheets, scrolling and backgrounding. */
@Composable
internal fun WatchWeeklySet(
    account: DroppedNeedle.Session, build: WeeklyRefresh, active: Boolean, expired: () -> Unit,
    complete: (WeeklyPage?) -> Unit
) {
    val language = LocalLanguage.current.active
    val phase by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = active && phase.isAtLeast(Lifecycle.State.RESUMED) && LocalWindowInfo.current.isWindowFocused
    val apply by rememberUpdatedState(complete)
    LaunchedEffect(account, build, visible) {
        if (!visible || account.offlineOnly) return@LaunchedEffect
        try {
            val next = build.settled(account, language)
            ensureActive()
            if (!account.offlineOnly) apply(next)
        } catch (_: SessionExpired) {
            ensureActive()
            expired()
        }
    }
}
