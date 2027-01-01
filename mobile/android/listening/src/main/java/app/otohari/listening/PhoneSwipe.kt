package app.otohari.listening

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.launch
import kotlin.math.abs

internal sealed interface SwipeTarget {
    data class Settings(val query: String = "", val scroll: Int = 0) : SwipeTarget
    data object Browse : SwipeTarget
    data class Section(val tab: PhoneTab, val offline: Boolean, val home: app.otohari.home.HomeModel?) : SwipeTarget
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
    var homeSample: HomeSwipeSample? = null
    // Keep only recent, already decoded covers for the first frame of a return drag.
    // The host is scoped to the active session. Never use these as offline/download data.
    val albumPreviews = object : android.util.LruCache<String, android.graphics.Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    var viewport = IntSize.Zero
    var origin = IntOffset.Zero
    var slide by mutableStateOf<PhoneSlide?>(null)
    var offset by mutableFloatStateOf(0f)
    var sectionAction by mutableStateOf<SectionAction?>(null)
    var edgeAction by mutableStateOf<EdgeAction?>(null)
    var browse: @Composable ColumnScope.(LibraryPlayer?) -> Unit = {}
    var playerPreview: (@Composable ColumnScope.() -> Unit)? = null
    var childOwnsHorizontal = false
    var skipReveal = false

    fun reset() {
        slide = null
        offset = 0f
    }
}

internal val LocalPhoneMotion = staticCompositionLocalOf<PhoneMotion?> { null }

internal class SectionAction(
    val current: PhoneTab,
    val tabs: List<PhoneTab>,
    val offline: Boolean,
    val home: app.otohari.home.HomeModel?,
    val perform: (PhoneTab) -> Unit
) {
    fun target(step: Int): PhoneTab? {
        val index = tabs.indexOf(current)
        if (index < 0) return null
        return tabs.getOrNull(index + step)
    }
}

@Composable
internal fun SectionGesture(
    current: PhoneTab?,
    tabs: List<PhoneTab>,
    offline: Boolean,
    home: app.otohari.home.HomeModel?,
    enabled: Boolean,
    perform: (PhoneTab) -> Unit
) {
    val host = LocalPhoneMotion.current ?: return
    if (!enabled || current == null || current !in tabs) return
    val action by rememberUpdatedState(perform)
    DisposableEffect(host, current, tabs, offline, home) {
        val binding = SectionAction(current, tabs, offline, home) { action(it) }
        host.sectionAction = binding
        onDispose { if (host.sectionAction === binding) host.sectionAction = null }
    }
}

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


internal class EdgeAction(val preview: SwipeTarget?, val enabled: () -> Boolean) {
    var leadingDown: androidx.compose.ui.input.pointer.PointerId? = null
}

/** Bind only while a child page is visible. Changing route cancels a pending release. */
@Composable
internal fun PhoneEdgeBack(route: Any, preview: SwipeTarget? = null, enabled: () -> Boolean = { true }) {
    val host = LocalPhoneMotion.current ?: return
    // Removing a parent pointer modifier during a long press also cancels
    // the child's range selection. Keep the owner stable until the route changes.
    val eligible by rememberUpdatedState(enabled)
    DisposableEffect(host, route, preview) {
        val action = EdgeAction(preview) { eligible() }
        host.edgeAction = action
        onDispose { if (host.edgeAction === action) host.edgeAction = null }
    }
}

/** Receive touches in the gutter outside the usual phone padding. System Back
 * remains enabled and both paths invoke the innermost registered BackHandler. */
@Composable
internal fun ListeningColumn(player: LibraryPlayer?, television: Boolean, modifier: Modifier,
                             content: @Composable ColumnScope.() -> Unit) {
    if (television || player == null) {
        Column(modifier, content = content)
        return
    }
    val host = remember(player) { PhoneMotion() }
    val style by player.preferences.interfaceAppearance.collectAsState()
    CompositionLocalProvider(LocalPhoneMotion provides host, LocalInterface provides style) {
        val action = host.edgeAction
        val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        val edge = if (action == null || dispatcher == null) Modifier else Modifier.dragPage(action,
            target = { action.preview },
            accepts = { action === host.edgeAction && action.enabled() && dispatcher.hasEnabledCallbacks() },
            move = { dispatcher.onBackPressed() }, host = host)
        val section = host.sectionAction
        val swipe = if (section == null) Modifier else Modifier.dragPage(section,
            target = { step ->
                section.target(step)?.let {
                    if (it == PhoneTab.Settings) SwipeTarget.Settings()
                    else SwipeTarget.Section(it, section.offline, section.home)
                }
            },
            accepts = { step -> section === host.sectionAction && section.target(step) != null },
            move = { step -> section.target(step)?.let(section.perform) }, host = host)
        Column(edge.then(swipe).then(modifier), content = content)
    }
}

@Composable
internal fun PhoneSwipeHost(account: DroppedNeedle.Session, library: LibraryPlayer, content: @Composable () -> Unit) {
    val host = LocalPhoneMotion.current ?: remember(account, library) { PhoneMotion() }
    CompositionLocalProvider(LocalPhoneMotion provides host) {
        val viewport = Modifier.fillMaxSize().onGloballyPositioned {
            host.origin = it.positionInRoot().round()
            host.viewport = it.size
        }
        SwipeLayers(account, library, host, viewport, sections = false, content = content)
    }
}

// Section changes belong to the browse pane. Its live dock (and a tablet's
// other panes) stay outside both the moving page and its read-only preview.
@Composable
internal fun ColumnScope.SectionSwipeHost(
    account: DroppedNeedle.Session, library: LibraryPlayer, content: @Composable ColumnScope.() -> Unit
) {
    val host = LocalPhoneMotion.current
    if (host == null) {
        content()
        return
    }
    SwipeLayers(account, library, host, Modifier.fillMaxSize(), sections = true) {
        Column(Modifier.fillMaxSize(), content = content)
    }
}

// A split pane only needs to travel its own width over a full gesture.
private fun PhoneMotion.pageOffset(width: Float, sections: Boolean): Float =
    if (sections && viewport.width > 0) offset * (width / viewport.width) else offset

@Composable
private fun SwipeLayers(
    account: DroppedNeedle.Session, library: LibraryPlayer, host: PhoneMotion,
    modifier: Modifier, sections: Boolean, content: @Composable () -> Unit
) {
    val slide = host.slide?.takeIf { (it.target is SwipeTarget.Section) == sections }
    Box(modifier.graphicsLayer { clip = slide != null }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationX = if (slide != null && !slide.vertical && slide.region == null)
                host.pageOffset(size.width, sections) else 0f
            // Queue and Now Playing are sheets. Keep the lower surface stationary.
            translationY = if (slide?.vertical == true && slide.step < 0) host.offset else 0f
        }) { content() }
        val target = slide?.target ?: return@Box
        val area = slide.region
        val frame = if (area == null) Modifier.fillMaxSize() else with(androidx.compose.ui.platform.LocalDensity.current) {
            Modifier.absoluteOffset { area.origin - host.origin }.size(area.size.width.toDp(), area.size.height.toDp())
        }
        // These are display-only copies. A second finger, keyboard or accessibility
        // service must never activate a button or focus the preview's search field.
        Box(frame.clipToBounds().drawWithContent {
            if (slide.vertical && slide.step < 0) {
                clipRect(bottom = host.offset.coerceIn(0f, size.height)) { this@drawWithContent.drawContent() }
            } else drawContent()
        }.clearAndSetSemantics {}.focusProperties { canFocus = false }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = if (slide.vertical) 0f else host.pageOffset(size.width, sections) + slide.step * size.width
                translationY = if (slide.vertical && slide.step > 0) host.offset + size.height else 0f
            }) {
                SwipePreview(target, account, library, host.browse)
            }
        }
    }
}

/** Reserve the entire pointer stream for a nested horizontal control.
 * The outer recognizer clears this flag on Initial down, the child sets it
 * on Main down, before any movement can start scrolling the parent list. */
@Composable
internal fun Modifier.ownHorizontalDrag(): Modifier {
    val host = LocalPhoneMotion.current ?: return this
    return pointerInput(host) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            host.childOwnsHorizontal = true
        }
    }
}

@Composable
internal fun Modifier.dragPage(
    id: Any, vertical: Boolean = false, region: DragRegion? = null,
    target: (Int) -> SwipeTarget?, accepts: (Int) -> Boolean, move: (Int) -> Unit,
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

    val backStep = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1 else -1
    val owner = remember(host, id, duration, region, backStep) { Any() }
    DisposableEffect(owner) {
        onDispose { if (host.slide?.owner === owner) host.reset() }
    }
    val gesture = surface.pointerInput(owner) {
        awaitEachGesture {
            // Register the leading pointer before the first move. Sliders,
            // scrolling lists and mini-player gestures keep first refusal.
            val fullPageHorizontal = id is SectionAction
            // Queue receives a pull at the top before LazyColumn can consume it
            // as overscroll. Its row grips and selection handler still see it first.
            val pass = if (fullPageHorizontal || id == PlayerPane.Queue) PointerEventPass.Initial else PointerEventPass.Main
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (fullPageHorizontal) host.childOwnsHorizontal = false
            if (id is EdgeAction) {
                val distance = if (backStep == 1) size.width - down.position.x else down.position.x
                id.leadingDown = down.id.takeIf { distance <= 24.dp.toPx() && id.enabled() }
                if (id.leadingDown == null) return@awaitEachGesture
            }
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
                    val touch = awaitPointerEvent(pass).changes.singleOrNull() ?: break
                    if (fullPageHorizontal && (host.childOwnsHorizontal || active == null &&
                        touch.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis)) break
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
                        if (id is EdgeAction && (step != backStep || abs(along) < abs(across) * 1.4f)) break
                        val destination = preview(step)
                        if (id is SectionAction && step == backStep && host.edgeAction?.leadingDown == down.id) break
                        active = PhoneSlide(owner, if (duration > 0) destination else null, step, vertical, region)
                        host.slide = active
                    }
                    touch.consume()
                    if (duration > 0) host.offset = -active.step * (-active.step * along).coerceIn(0f, span)
                    if (!touch.pressed) {
                        val distance = along / density
                        val cross = across / density
                        val velocity = distance * 1000 / (touch.uptimeMillis - down.uptimeMillis).coerceAtLeast(1)
                        commit = when (id) {
                            is PlayerPane -> id.swipe(cross, distance) != null && distance * active.step < 0
                            is EdgeAction -> -distance * backStep >= 32f && abs(distance) >= abs(cross) * 1.4f &&
                                (-along * backStep >= span * .35f || -velocity * backStep >= 500f)
                            else -> SwipePage.swipe(distance, cross, velocity) == active.step
                        }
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
                        animate(host.offset, end, animationSpec = tween(ms, easing = LinearOutSlowInEasing)) { v, _ ->
                            if (host.slide === transition) host.offset = v
                        }
                    }
                    if (host.slide === transition && complete && valid(step)) {
                        if (region == null) host.skipReveal = true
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
