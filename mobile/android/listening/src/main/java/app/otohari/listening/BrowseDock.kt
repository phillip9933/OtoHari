package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceAppearance
import app.otohari.core.PanelSurface

internal fun InterfaceAppearance.blurBehindDock(overlay: Boolean, sdk: Int): Boolean =
    overlay && surface == PanelSurface.Blur && blur > 0 && sdk >= 31

private class DockBackdrop(val page: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

private val LocalBackdrop = staticCompositionLocalOf<DockBackdrop?> { null }

// Record the page once, without its controls. Only the area behind each panel
// needs an offscreen blur pass. Foreground text and artwork stay sharp.
private fun Modifier.capturePage(backdrop: DockBackdrop?) = if (backdrop == null) this else
    onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        backdrop.page.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.page)
    }

@Composable
internal fun Modifier.dockBlur(radius: Int): Modifier {
    val backdrop = LocalBackdrop.current ?: return this
    val position = remember { mutableStateOf(Offset.Zero) }
    val canvas = ink
    return onGloballyPositioned { position.value = it.positionInRoot() }.drawWithCache {
        val pixels = radius.dp.toPx()
        val strip = obtainGraphicsLayer().apply {
            renderEffect = BlurEffect(pixels, pixels, TileMode.Clamp)
        }
        onDrawBehind {
            val offset = backdrop.origin - position.value
            strip.record {
                // Cover the sharp original even where the page itself is transparent.
                drawRect(canvas)
                translate(offset.x, offset.y) { drawLayer(backdrop.page) }
            }
            drawLayer(strip)
        }
    }
}

// Tracks whether a BrowseDock is currently mounted so ListeningActivity keeps
// bottom controls pinned under the software keyboard instead of lifting them.
internal class DockImeHost {
    var activeCount by mutableIntStateOf(0)
    val hasDock get() = activeCount > 0
}

internal val LocalDockImeHost = staticCompositionLocalOf<DockImeHost?> { null }

// Scroll content owns this inset, never its viewport. The last row clears both
// floating panels and the software keyboard even with large text, a custom mini player or no track loaded.
internal val LocalDockInset = compositionLocalOf { 0.dp }

@Composable
internal fun ColumnScope.BrowseDock(
    floating: Boolean,
    controls: @Composable ColumnScope.() -> Unit,
    allowDockedOverlay: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val imeHost = LocalDockImeHost.current
    DisposableEffect(imeHost) {
        if (imeHost != null) {
            imeHost.activeCount++
            onDispose { imeHost.activeCount-- }
        } else onDispose {}
    }
    val style = LocalInterface.current
    val overlay = floating || (allowDockedOverlay && style.surface != PanelSurface.Solid)
    var height by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val controlsHeight = with(density) { height.toDp() }
    val imeBottom = with(density) {
        WindowInsets.ime.exclude(WindowInsets.systemBars).getBottom(this).coerceAtLeast(0).toDp()
    }
    val dockInset = if (overlay && height > 0) controlsHeight + (if (floating) 8.dp else 0.dp) else 0.dp
    val imeInset = if (overlay) imeBottom else (imeBottom - controlsHeight).coerceAtLeast(0.dp)
    val inset = maxOf(dockInset, imeInset)
    val backdrop = if (style.blurBehindDock(overlay, android.os.Build.VERSION.SDK_INT)) {
        val page = rememberGraphicsLayer()
        remember(page) { DockBackdrop(page) }
    } else null
    Box(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalDockInset provides inset) {
                Column(Modifier.fillMaxWidth().weight(1f).capturePage(backdrop), content = content)
            }
            if (!overlay) Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height }, content = controls)
        }
        if (overlay) CompositionLocalProvider(LocalBackdrop provides backdrop) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { height = it.height }, content = controls)
        }
    }
}
