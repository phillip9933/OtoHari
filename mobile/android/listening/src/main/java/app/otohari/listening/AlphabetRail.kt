package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The rail is a sibling of the list. A scrub never starts row selection or scrolls the page. */
@Composable
internal fun AlphabetRail(sort: LibrarySort, picks: List<Pick>, tracks: List<Track>,
                          columns: Int, scroll: LazyListState, next: String?, busy: Boolean,
                          failed: Boolean, more: () -> Unit) {
    val language = LocalLanguage.current.active
    val letters = if (sort.descending) AlphabetJump.letters.reversed() else AlphabetJump.letters
    val tick = LocalHapticFeedback.current
    var index by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf<AlphabetJump?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val count = if (picks.isNotEmpty()) picks.size else tracks.size

    fun select(i: Int, commit: Boolean) {
        if (index != i) tick.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        index = i
        notice = null
        jump = if (commit) AlphabetJump(letters[i]) else null
    }

    LaunchedEffect(notice) {
        if (notice != null) { delay(1900); notice = null }
    }
    LaunchedEffect(jump, busy, count, next, columns) {
        val request = jump ?: return@LaunchedEffect
        if (busy) return@LaunchedEffect
        val result = request.advance(count, next) { i ->
            if (picks.isNotEmpty()) {
                val pin = picks[i].pin
                if (sort.field == LibraryField.Artist) pin.detail else pin.title
            } else when (sort.field) {
                LibraryField.Artist -> tracks[i].artist
                LibraryField.Album -> tracks[i].album
                else -> tracks[i].title
            }
        }
        when (result) {
            is AlphabetJump.Step.Found -> {
                // Rows end at the list footer. Derive the header count after the page is measured.
                withFrameNanos { }
                val items = scroll.layoutInfo.totalItemsCount
                val header = items - (count + columns - 1) / columns - (if (next != null) 1 else 0)
                scroll.scrollToItem((header + result.index / columns).coerceAtLeast(0))
            }
            AlphabetJump.Step.More -> if (!failed) { more(); return@LaunchedEffect }
                else notice = language[InterfaceLabel.Retry]
            AlphabetJump.Step.Missing -> notice = language[InterfaceLabel.SearchNoMatch]
            AlphabetJump.Step.Stopped -> notice = language[InterfaceLabel.LoadMore]
        }
        jump = null
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = LocalDockInset.current), contentAlignment = Alignment.CenterEnd) {
        val height = minOf(405.dp, maxHeight)
        val stride = if (height >= 300.dp) 1 else if (height >= 160.dp) 2 else 4
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dragging || jump != null || notice != null) {
                val text = letters[index].toString() + (notice?.let { " · $it" } ?: if (jump != null) "…" else "")
                Text(text, Modifier.widthIn(max = 190.dp).background(panel, RoundedCornerShape(12.dp)).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    color = lime, fontSize = if (notice != null) 15.sp else 26.sp)
            }
            Box(Modifier.width(32.dp).height(height).ownHorizontalDrag()
                .semantics(mergeDescendants = true) {
                    contentDescription = language[InterfaceLabel.JumpToLetter]
                    stateDescription = letters[index].toString()
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..26f, 25)
                    setProgress { select(it.roundToInt().coerceIn(letters.indices), true); true }
                }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val i = when (event.key) {
                        Key.DirectionDown, Key.DirectionRight -> index + 1
                        Key.DirectionUp, Key.DirectionLeft -> index - 1
                        Key.MoveHome -> 0
                        Key.MoveEnd -> letters.lastIndex
                        else -> letters.indexOf(event.utf16CodePoint.toChar().uppercaseChar()).takeIf { it >= 0 }
                            ?: return@onKeyEvent false
                    }
                    select(i.coerceIn(letters.indices), true)
                    true
                }.focusable()
                .pointerInput(letters) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        dragging = true
                        try {
                            select(AlphabetJump.index(down.position.y / size.height), false)
                            while (true) {
                                val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (point.isConsumed) break
                                point.consume()
                                select(AlphabetJump.index(point.position.y / size.height), !point.pressed)
                                if (!point.pressed) break
                            }
                        } finally { dragging = false }
                    }
                }, contentAlignment = Alignment.TopCenter) {
                letters.forEachIndexed { i, letter ->
                    if (i % stride == 0) Text(letter.toString(), Modifier
                        .offset(y = height * ((i + .5f) / letters.length) - 6.dp).clearAndSetSemantics {},
                        fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold,
                        color = if (i == index) lime else muted)
                }
            }
        }
    }
}
