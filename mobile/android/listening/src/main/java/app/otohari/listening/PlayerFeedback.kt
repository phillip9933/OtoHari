package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Keep the same focus targets while a different song's marks are loading. */
@Composable
internal fun PlayerFeedback(session: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                            field: FeedbackField, active: Boolean, open: () -> Unit, changed: () -> Unit,
                            glyph: Int? = null, plain: Boolean = false) {
    val id = track.id
    val store = library.downloads
    val ready = store?.status?.collectAsState()?.value?.ready != false
    val ledger = store?.feedback?.collectAsState()?.value
    val saved = store?.takeIf { ready && it.keepsFeedback(id) }
    val unavailable = !ready || saved?.feedbackStatus?.collectAsState()?.value?.unreadable == true
    val online = !session.offlineOnly && store?.online != false
    val edit = if (saved != null) ledger?.get(id, field) else null
    val scope = rememberCoroutineScope()
    var remote by remember(session, id, field, saved) { mutableStateOf<Int?>(null) }
    var busy by remember(session, id, field) { mutableStateOf(false) }
    var failed by remember(session, id, field) { mutableStateOf(false) }
    var revision by remember(session, id, field) { mutableIntStateOf(0) }
    LaunchedEffect(session, id, field, saved, active, unavailable, online) {
        if (!active || unavailable || !online || busy) return@LaunchedEffect
        val start = revision
        remote = null
        failed = false
        if (edit != null && edit.state != FeedbackState.Confirmed) return@LaunchedEffect
        try {
            val value = when (field) {
                FeedbackField.Favorite -> session.favoriteStatus(track)?.let { if (it) 1 else 0 }
                FeedbackField.Rating -> session.rating(track)
            } ?: return@LaunchedEffect
            ensureActive()
            if (revision == start) {
                if (saved != null) saved.observe(id, field, value, edit) else remote = value
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { /* An absent match is unknown. Keep any saved choice. */ }
    }

    val value = if (unavailable) null else if (saved != null) edit?.value else if (online) remote else null
    val mark = PlaybackMark(id, field, value, edit?.state)
    fun choose(star: Int?) {
        if (!active || busy || library.current?.id != id) return
        val target = mark.target(id, star)
        if (failed || target == null || saved != null && saved.feedback.value[id, field] != edit) {
            open()
            return
        }
        busy = true
        revision++
        scope.launch {
            try {
                if (saved != null) saved.edit(id, field, target)
                else {
                    remote = when (field) {
                        FeedbackField.Favorite -> if (session.favorite(track, target == 1)) 1 else 0
                        FeedbackField.Rating -> session.rate(track, target)
                    }
                    failed = remote != target
                    changed()
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }

    val key = LocalDeckKey.current ?: DeckKey(DeckKeyStyle.Outline, null)
    val favorite = field == FeedbackField.Favorite
    val phone = LocalPhoneGridButton.current
    val pulse = rememberPlayerPulse(phone)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val count = if (favorite) 1 else key.starCount(maxWidth)
        val size = minOf(glyph ?: 24, (maxWidth.value / count * .72f).toInt(), (maxHeight.value * .7f).toInt()).coerceAtLeast(10)
        Row(Modifier.fillMaxSize()) {
            repeat(count) { index ->
                val star = (index + 1).takeIf { count > 1 }
                val lit = (value ?: 0) > index
                val label = when {
                    failed -> "Couldn’t save. Review song changes"
                    busy -> "Saving"
                    else -> mark.label(star) + (if (!favorite && value != null) ", $value of 5" else "") +
                        (if (edit?.state == FeedbackState.Waiting) ", waiting to sync" else "")
                }
                if (phone != null && count == 1) {
                    // Compact ratings open the picker. Keep the same five stars as the editor.
                    PhoneGridControl(phone, label, active = favorite && lit, rating = value) { choose(null) }
                } else if (phone != null) {
                    IconButton(onClick = { pulse(); choose(star) }, modifier = Modifier.weight(1f).fillMaxHeight()
                        .semantics { contentDescription = label; selected = lit }) { PhoneGridStar(phone, lit) }
                } else if (plain && (favorite || count > 1)) {
                    val icon = when {
                        favorite -> if (lit) R.drawable.oh_heart_filled else R.drawable.oh_heart
                        lit -> R.drawable.oh_star_filled
                        else -> R.drawable.oh_star
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        PlaybackIcon(label, icon, size = size, active = lit) { choose(star) }
                    }
                } else DeckButton(key, label, Modifier.weight(1f), active = lit, click = { choose(star) }) { color ->
                    if (key.vectorMarks && key.tile != null) {
                        ClassicMark(key.tile, color, lit, value?.takeIf { !favorite && star == null })
                        return@DeckButton
                    }
                    val symbol = when {
                        favorite -> if (lit) "♥" else "♡"
                        star == null && lit -> "★$value"
                        lit -> "★"
                        else -> "☆"
                    }
                    val font = if (symbol.length > 1) size * .72f else size.toFloat()
                    Text(symbol, color = color, fontSize = font.sp, lineHeight = font.sp, maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics {})
                }
            }
        }
        val status = when {
            failed || edit?.state == FeedbackState.Blocked -> "!"
            busy || edit?.state == FeedbackState.Waiting -> "…"
            else -> null
        }
        if (status != null) Text(status, color = lime, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopEnd).clearAndSetSemantics {})
    }
}
