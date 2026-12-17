package app.otohari.listening

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.launch
import kotlin.math.abs

internal sealed interface SwipeTarget {
    data object Settings : SwipeTarget
    data object Browse : SwipeTarget
    data class Detail(val pin: Pin, val albumTurn: AlbumTurn?) : SwipeTarget
    data class Song(val step: Int) : SwipeTarget
    data class Player(val pane: PlayerPane) : SwipeTarget
}

internal class DragRegion {
    var origin = IntOffset.Zero
    var size = IntSize.Zero
}

internal data class PhoneSlide(val owner: Any, val target: SwipeTarget?, val step: Int, val vertical: Boolean, val region: DragRegion?)

/** One gesture owns the viewport. Only the layer transforms observe the pixel offset. */
internal class PhoneMotion {
    // Keep only recent, already decoded covers for the first frame of a return drag.
    // The host is scoped to the active session. Never use these as offline/download data.
    val albumPreviews = object : android.util.LruCache<String, android.graphics.Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    var viewport = IntSize.Zero
    var origin = IntOffset.Zero
    var slide by mutableStateOf<PhoneSlide?>(null)
    var offset by mutableFloatStateOf(0f)
    var settingsAction by mutableStateOf<SettingsAction?>(null)
    var browse: @Composable ColumnScope.(LibraryPlayer?) -> Unit = {}
    var skipReveal = false

    fun reset() {
        slide = null
        offset = 0f
    }
}

internal val LocalPhoneMotion = staticCompositionLocalOf<PhoneMotion?> { null }
internal class SettingsAction(val open: Boolean, val perform: () -> Unit)

/** Back and the collapse key settle the same route as a completed downward drag. */
@Composable
internal fun playerReturn(enabled: Boolean, close: () -> Unit): () -> Unit {
    val host = LocalPhoneMotion.current ?: return close
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(close)
    val active by rememberUpdatedState(enabled)
    val duration = LocalInterface.current.motion.duration
    return {
        val height = host.viewport.height.toFloat()
        when {
            // A grid swipe calls its Close action after already animating the route.
            host.skipReveal -> latest()
            host.slide != null -> Unit
            !active || height <= 0 || duration <= 0 || scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f -> latest()
            else -> {
                val slide = PhoneSlide(Any(), SwipeTarget.Player(PlayerPane.Mini), -1, true, null)
                host.slide = slide
                scope.launch {
                    try {
                        animate(0f, height, animationSpec = tween(duration, easing = FastOutSlowInEasing)) { y, _ ->
                            if (host.slide === slide) host.offset = y
                        }
                        if (host.slide === slide && active) {
                            host.skipReveal = true
                            latest()
                        }
                    } finally {
                        if (host.slide === slide) host.reset()
                    }
                }
            }
        }
    }
}


@Composable
internal fun SettingsGesture(open: Boolean, enabled: Boolean, perform: () -> Unit) {
    val host = LocalPhoneMotion.current ?: return
    if (!enabled) return
    val action by rememberUpdatedState(perform)
    DisposableEffect(host, open) {
        val binding = SettingsAction(open) { action() }
        host.settingsAction = binding
        onDispose { if (host.settingsAction === binding) host.settingsAction = null }
    }
}

@Composable
internal fun PhoneSwipeHost(account: DroppedNeedle.Session, library: LibraryPlayer, content: @Composable () -> Unit) {
    val host = remember(account, library) { PhoneMotion() }
    val action = host.settingsAction
    val settings = if (action == null) Modifier else Modifier.dragPage(action,
        target = { if (action.open) SwipeTarget.Settings else SwipeTarget.Browse },
        accepts = { action === host.settingsAction && it == (if (action.open) 1 else -1) },
        move = { action.perform() }, host = host)
    CompositionLocalProvider(LocalPhoneMotion provides host) {
        Box(Modifier.fillMaxSize().graphicsLayer { clip = host.slide != null }.onGloballyPositioned {
            host.origin = it.positionInRoot().round()
            host.viewport = it.size
        }.then(settings)) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val slide = host.slide
                translationX = if (slide != null && !slide.vertical && slide.region == null) host.offset else 0f
                translationY = if (slide?.vertical == true) host.offset else 0f
            }) { content() }
            val slide = host.slide ?: return@Box
            val target = slide.target ?: return@Box
            val area = slide.region
            val frame = if (area == null) Modifier.fillMaxSize() else with(androidx.compose.ui.platform.LocalDensity.current) {
                Modifier.absoluteOffset { area.origin - host.origin }.size(area.size.width.toDp(), area.size.height.toDp())
            }
            // These are display-only copies. A second finger, keyboard or accessibility
            // service must never activate a button or focus the preview's search field.
            Box(frame.clipToBounds().clearAndSetSemantics {}.focusProperties { canFocus = false }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    translationX = if (slide.vertical) 0f else host.offset + slide.step * size.width
                    translationY = if (slide.vertical) host.offset + slide.step * size.height else 0f
                }) {
                    SwipePreview(target, account, library, host.browse)
                }
            }
        }
    }
}

@Composable
internal fun Modifier.dragPage(
    id: Any, vertical: Boolean = false, region: DragRegion? = null,
    target: (Int) -> SwipeTarget, accepts: (Int) -> Boolean, move: (Int) -> Unit,
    host: PhoneMotion? = LocalPhoneMotion.current
): Modifier {
    if (host == null) return this
    val scope = rememberCoroutineScope()
    val preview by rememberUpdatedState(target)
    val valid by rememberUpdatedState(accepts)
    val navigate by rememberUpdatedState(move)
    val duration = if (scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f) 0
        else LocalInterface.current.motion.duration
    val surface = if (region == null) this else onGloballyPositioned {
        region.origin = it.positionInRoot().round()
        region.size = it.size
    }.clipToBounds()

    val owner = remember(host, id, duration, region) { Any() }
    DisposableEffect(owner) {
        onDispose { if (host.slide?.owner === owner) host.reset() }
    }
    val gesture = surface.pointerInput(owner) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (host.slide != null) return@awaitEachGesture
            val span = when {
                vertical -> host.viewport.height
                region != null -> region.size.width
                else -> host.viewport.width
            }.toFloat()
            if (span <= 0) return@awaitEachGesture
            var delta = Offset.Zero
            var active: PhoneSlide? = null
            var commit = false
            try {
                while (true) {
                    val touch = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (touch.id != down.id || touch.isConsumed) break
                    // The child moves underneath the pointer. Use changes in the same coordinate frame.
                    delta += touch.position - touch.previousPosition
                    val along = if (vertical) delta.y else delta.x
                    val across = if (vertical) delta.x else delta.y
                    if (active == null) {
                        if (host.slide != null) break
                        if (delta.getDistance() < viewConfiguration.touchSlop) {
                            if (!touch.pressed) break
                            continue
                        }
                        if (abs(along) < abs(across) * (if (vertical) 1.5f else 1.2f)) break
                        val step = if (along < 0) 1 else -1
                        if (!valid(step)) break
                        active = PhoneSlide(owner, if (duration > 0) preview(step) else null, step, vertical, region)
                        host.slide = active
                    }
                    touch.consume()
                    if (duration > 0) host.offset = -active.step * (-active.step * along).coerceIn(0f, span)
                    if (!touch.pressed) {
                        val distance = along / density
                        val cross = across / density
                        val velocity = distance * 1000 / (touch.uptimeMillis - down.uptimeMillis).coerceAtLeast(1)
                        commit = if (id is PlayerPane) id.swipe(cross, distance) != null && distance * active.step < 0
                            else SwipePage.swipe(distance, cross, velocity) == active.step
                        break
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (active != null && host.slide === active) host.reset()
                throw cancelled
            }
            val transition = active ?: return@awaitEachGesture
            scope.launch {
                try {
                    val step = transition.step
                    val complete = commit && valid(step)
                    val end = if (complete) -step * span else 0f
                    if (duration > 0 && end != host.offset) {
                        val ms = (duration * abs(end - host.offset) / span).toInt().coerceAtLeast(80)
                        animate(host.offset, end, animationSpec = tween(ms, easing = FastOutSlowInEasing)) { v, _ ->
                            if (host.slide === transition) host.offset = v
                        }
                    }
                    if (host.slide === transition && complete && valid(step)) {
                        if (region == null || transition.target is SwipeTarget.Detail) host.skipReveal = true
                        navigate(step)
                    }
                } finally {
                    if (host.slide === transition) host.reset()
                }
            }
        }
    }
    return if (region == null) gesture else gesture.graphicsLayer {
        translationX = if (host.slide?.region === region) host.offset else 0f
    }
}
