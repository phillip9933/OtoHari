package app.otohari.listening

import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import kotlin.math.abs

/** The list owns the gesture so scrolling the source grip off screen doesn't end the drag.
 * The owner replaces this instance whenever the queue occurrence or playlist changes. */
internal class RowMoves(private val list: LazyListState, private val prefix: Int,
                        private val range: IntRange, private val move: (Int, Int) -> Unit) {
    private val handles = mutableMapOf<Int, LayoutCoordinates>()
    private var viewport: LayoutCoordinates? = null
    private var source by mutableStateOf<Int?>(null)
    private var target by mutableStateOf<Int?>(null)
    private var y = 0f

    private fun destination(): Int? {
        val layout = list.layoutInfo
        val cursor = y + layout.viewportStartOffset
        if (cursor !in layout.viewportStartOffset.toFloat()..layout.viewportEndOffset.toFloat()) return null
        return layout.visibleItemsInfo.firstOrNull {
            cursor >= it.offset && cursor < it.offset + it.size + layout.mainAxisItemSpacing
        }?.index?.minus(prefix)?.takeIf { it in range }
    }

    @Composable
    fun surface(): Modifier {
        LaunchedEffect(source) {
            if (source == null) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val height = list.layoutInfo.viewportSize.height
                val edge = minOf(height / 4f, list.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: 0f)
                if (edge > 0 && y in 0f..height.toFloat()) {
                    val speed = when {
                        y < edge -> y - edge
                        y > height - edge -> y - height + edge
                        else -> 0f
                    }
                    if (speed != 0f) {
                        list.scrollBy(speed * 7f * ((now - previous) / 1e9f).coerceIn(0f, 0.05f))
                        target = destination()
                    }
                }
                previous = now
            }
        }
        return Modifier.onGloballyPositioned { viewport = it }.pointerInput(this) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val parent = viewport?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val start = handles.entries.firstOrNull { (_, grip) ->
                    grip.isAttached && parent.localBoundingBoxOf(grip).contains(down.position)
                }?.key ?: return@awaitEachGesture
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (change.id != down.id || change.isConsumed) break
                        if (source == null) {
                            if (!change.pressed) break // Leave taps to the button.
                            val delta = change.position - down.position
                            if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                            if (abs(delta.y) < viewConfiguration.touchSlop) continue
                            source = start
                        }
                        change.consume()
                        y = change.position.y
                        target = if (change.position.x in 0f..size.width.toFloat()) destination() else null
                        if (!change.pressed) {
                            target?.takeIf { it != start }?.let { move(start, it) }
                            break
                        }
                    }
                } finally {
                    source = null
                    target = null
                }
            }
        }
    }

    @Composable
    fun marker(index: Int): Modifier {
        val highlight = lime
        return Modifier.drawWithContent {
            val from = source
            if (from == index) drawRect(highlight.copy(alpha = 0.13f))
            drawContent()
            if (index == target && from != null && from != index) {
                val line = if (index > from) size.height else 0f
                drawLine(highlight, Offset(0f, line), Offset(size.width, line), 3.dp.toPx())
            }
        }
    }

    @Composable
    fun Grip(index: Int, title: String, icon: Int = R.drawable.oh_grip_vertical, exact: () -> Unit) {
        val language = LocalLanguage.current.active
        DisposableEffect(this, index) { onDispose { handles.remove(index) } }
        fun step(by: Int): Boolean {
            if (index + by !in range) return false
            move(index, index + by)
            return true
        }
        IconButton(onClick = exact, modifier = Modifier.size(48.dp)
            .onGloballyPositioned { handles[index] = it }
            .onPreviewKeyEvent { event ->
                val direction = when (event.key) {
                    Key.DirectionUp -> -1
                    Key.DirectionDown -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) step(direction)
                true
            }
            .semantics {
                contentDescription = language[InterfaceLabel.MoveSong] + " " + (index + 1) + " · " + title
                customActions = buildList {
                    if (index > range.first) add(CustomAccessibilityAction(language[InterfaceLabel.MoveUp]) { step(-1) })
                    if (index < range.last) add(CustomAccessibilityAction(language[InterfaceLabel.MoveDown]) { step(1) })
                }
            }) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = muted)
        }
    }
}
