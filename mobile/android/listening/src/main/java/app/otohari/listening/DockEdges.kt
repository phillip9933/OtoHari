package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

internal val PhoneSideInset = 16.dp
internal val PhoneEndInset = 8.dp

// The host captures these *before* systemBarsPadding consumes the insets.
internal data class DockEdges(val left: Int, val right: Int, val bottom: Int, val window: Int) {
    fun fullWidth(width: Int) = width + left + right == window
}

internal val LocalDockEdges = compositionLocalOf<DockEdges?> { null }

@Composable
internal fun phoneDockEdges(enabled: Boolean): DockEdges? {
    if (!enabled) return null
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val direction = LocalLayoutDirection.current
    val window = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) {
        DockEdges(PhoneSideInset.roundToPx() + bars.getLeft(this, direction),
            PhoneSideInset.roundToPx() + bars.getRight(this, direction),
            PhoneEndInset.roundToPx() + bars.getBottom(this), window)
    }
}

// Only the backing expands. Apply blur, gradients and the top hairline to the
// extended region together, keeping the foreground at its original size. A
// sidebar or split pane must not paint into the neighboring column.
internal fun Modifier.extendDock(edges: DockEdges?, bottom: Boolean) =
    if (edges == null) this else layout { child, bounds ->
        if (!edges.fullWidth(bounds.maxWidth)) {
            val placeable = child.measure(bounds)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        } else {
            val x = edges.left + edges.right
            val y = if (bottom) edges.bottom else 0
            val placeable = child.measure(bounds.offset(x, y))
            layout(placeable.width - x, placeable.height - y) { placeable.place(-edges.left, 0) }
        }
    }

internal fun Modifier.insetDockControls(edges: DockEdges?, bottom: Boolean) =
    if (edges == null) this else layout { child, bounds ->
        if (bounds.maxWidth != edges.window) {
            val placeable = child.measure(bounds)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        } else {
            val x = edges.left + edges.right
            val y = if (bottom) edges.bottom else 0
            val placeable = child.measure(bounds.offset(-x, -y))
            layout(placeable.width + x, placeable.height + y) { placeable.place(edges.left, 0) }
        }
    }
