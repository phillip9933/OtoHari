package app.otohari.listening

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.PlaybackPreferences
import kotlin.math.roundToInt

internal val LocalInterface = compositionLocalOf { InterfaceAppearance() }
private val LocalReveal = staticCompositionLocalOf<androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>?> { null }

@Composable
internal fun ColumnScope.PhoneInterface(account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean,
                                        content: @Composable ColumnScope.() -> Unit) {
    if (television) {
        content()
        return
    }
    val prefs = player.preferences
    val style by prefs.interfaceAppearance.collectAsState()
    val reveal = remember { Animatable(1f) }
    CompositionLocalProvider(LocalInterface provides style, LocalReveal provides reveal) {
        PhoneSwipeHost(account, player) {
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }, content = content)
        }
    }
}

@Composable
internal fun PhoneRouteMotion(vararg route: Any?) {
    val reveal = LocalReveal.current ?: return
    val duration = LocalInterface.current.motion.duration
    val host = LocalPhoneMotion.current
    val key = route.toList()
    var previous by remember { mutableStateOf(key) }
    LaunchedEffect(key, duration) {
        val sliding = host?.skipReveal == true
        host?.skipReveal = false
        if (key != previous && duration > 0 && !sliding) {
            previous = key
            reveal.snapTo(.8f)
            reveal.animateTo(1f, tween(duration * 7 / 10))
        } else {
            previous = key
            reveal.snapTo(1f)
        }
    }
}

@Composable
internal fun Modifier.phonePanel(fill: Color, shape: Shape, style: InterfaceAppearance = LocalInterface.current): Modifier {
    val base = clip(shape)
    return when (style.surface) {
        PanelSurface.Solid -> base.background(fill)
        PanelSurface.Glass -> base.background(fill.copy(alpha = .82f))
            .background(Brush.linearGradient(0f to Color.White.copy(alpha = .12f),
                .40f to Color.White.copy(alpha = .06f), .43f to Color.Transparent, 1f to lime.copy(alpha = .11f)))
            .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .48f),
                lettering.copy(alpha = .08f), lime.copy(alpha = .32f))), shape)
        PanelSurface.Blur -> base.dockBlur(style.blur)
            .background(fill.copy(alpha = .77f + style.blur * .005f))
            .background(Brush.verticalGradient(listOf(lime.copy(alpha = .045f), Color.Transparent)))
    }
}

@Composable
internal fun PhoneInterfaceSettings(prefs: PlaybackPreferences) {
    val style by prefs.interfaceAppearance.collectAsState()
    val language = LocalLanguage.current.active
    val labels = mapOf(PanelSurface.Solid to InterfaceLabel.SolidThemeColor,
        PanelSurface.Glass to InterfaceLabel.Glass, PanelSurface.Blur to InterfaceLabel.Blur)
    val motions = mapOf(ScreenMotion.Off to InterfaceLabel.MotionOff,
        ScreenMotion.Quick to InterfaceLabel.MotionQuick, ScreenMotion.Gentle to InterfaceLabel.MotionGentle)
    val card = RoundedCornerShape(12.dp)
    Text(language[InterfaceLabel.PanelStyle], Modifier.padding(top = 6.dp), color = lime, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((surface, label) in labels) {
            val active = style.surface == surface
            val choice = style.copy(surface = surface)
            Column(Modifier.weight(1f).fillMaxHeight().clip(card).background(panel)
                .selectable(active, role = Role.RadioButton) { prefs.setInterface(choice) }) {
                Box(Modifier.fillMaxWidth().height(74.dp), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.oh_style_sample), null,
                        Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    if (surface == PanelSurface.Blur && style.blur > 0) {
                        // Align the sample behind the button at any window size without blurring the icon.
                        Image(painterResource(R.drawable.oh_style_sample), null, Modifier.matchParentSize()
                            .drawWithCache {
                                val inset = 7.dp.toPx().coerceAtMost(size.width / 2)
                                val y = (size.height - 32.dp.toPx()) / 2
                                val mask = Path().apply { addRoundRect(RoundRect(inset, y, size.width - inset,
                                    size.height - y, CornerRadius(6.dp.toPx()))) }
                                onDrawWithContent { clipPath(mask) { this@onDrawWithContent.drawContent() } }
                            }.blur(style.blur.dp), contentScale = ContentScale.Crop)
                    }
                    Box(Modifier.padding(horizontal = 7.dp).fillMaxWidth().height(32.dp).clip(RoundedCornerShape(6.dp))) {
                        Row(Modifier.matchParentSize().phonePanel(panel, RoundedCornerShape(6.dp), choice)
                            .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(14.dp), tint = lettering)
                            Spacer(Modifier.width(5.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Box(Modifier.fillMaxWidth(.7f).height(2.dp).background(lettering))
                                Box(Modifier.fillMaxWidth(.45f).height(2.dp).background(muted))
                            }
                        }
                    }
                    if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.align(Alignment.TopEnd)
                        .padding(6.dp).size(18.dp).background(actionFill, CircleShape).padding(2.dp), tint = actionInk)
                }
                Text(language[label], Modifier.padding(8.dp), color = lettering, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
            }
        }
    }
    Text(language[InterfaceLabel.PanelStyleGuide], color = muted, style = MaterialTheme.typography.bodySmall)
    if (style.surface == PanelSurface.Blur) {
        val strength = language[InterfaceLabel.BlurStrength]
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strength, Modifier.weight(1f))
            Text(style.blur.toString(), color = lime)
        }
        Slider(style.blur.toFloat(), { prefs.setInterface(style.copy(blur = it.roundToInt())) },
            Modifier.fillMaxWidth().ownHorizontalDrag().semantics { contentDescription = strength }, valueRange = 0f..24f, steps = 23)
    }
    Column(Modifier.fillMaxWidth().phonePanel(panel, card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(language[InterfaceLabel.ScreenTransitions])
        PhoneChoice(language[InterfaceLabel.ScreenTransitions], ScreenMotion.entries, style.motion,
            { language[motions.getValue(it)] }) { prefs.setInterface(style.copy(motion = it)) }
        Text(language[InterfaceLabel.TransitionGuide], color = muted, style = MaterialTheme.typography.bodySmall)
    }
    PhoneRestore(language[InterfaceLabel.RestoreStyle]) { prefs.setInterface(style.resetStyle()) }
}

@Composable
private fun PhoneRestore(label: String, restore: () -> Unit) {
    val reset = RoundedCornerShape(12.dp)
    Text(label, Modifier.heightIn(min = 48.dp).phonePanel(phoneRaised, reset)
        .clickable(role = Role.Button, onClick = restore)
        .padding(horizontal = 16.dp, vertical = 12.dp), color = lettering, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun PhoneSettingTitle(text: String) {
    Text(text, Modifier.padding(bottom = 6.dp), color = lime, fontSize = 32.sp, lineHeight = 34.sp,
        fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
}

@Composable
internal fun <T> PhoneChoice(name: String, options: List<T>, value: T, label: (T) -> String, choose: (T) -> Unit) {
    PhoneChoice(name, options, value, label, preview = null, choose = choose)
}

@Composable
internal fun <T> PhoneChoice(name: String, options: List<T>, value: T, label: (T) -> String,
                             preview: (@Composable (T) -> Unit)?, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).phonePanel(phoneRaised, shape)
            .clickable(role = Role.DropdownList, onClickLabel = name) { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (preview != null) {
                preview(value)
                Spacer(Modifier.width(10.dp))
            }
            Text(label(value), Modifier.weight(1f), color = lettering)
            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp), tint = lettering)
        }
        ListeningMenu(open, { open = false }) {
            for (item in options) DropdownMenuItem(
                text = { Text(label(item), color = if (value == item) lime else lettering) },
                leadingIcon = if (preview == null) null else { { preview(item) } },
                trailingIcon = if (value == item) {
                    { Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = lime) }
                } else null,
                onClick = {
                    open = false
                    choose(item)
                }
            )
        }
    }
}

@Composable
private fun MiniRow(title: String, picker: Boolean = false, content: @Composable () -> Unit) {
    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
    if (picker && large) Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(title, color = lettering)
        content()
    } else Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 6.dp), color = lettering)
        if (picker) Box(Modifier.weight(1f).padding(vertical = 3.dp)) { content() } else content()
    }
}

@Composable
internal fun PhoneMiniSettings(prefs: PlaybackPreferences) {
    val layout by prefs.mini.collectAsState()
    val card = RoundedCornerShape(12.dp)
    val line = muted.copy(alpha = .35f)
    val language = LocalLanguage.current.active
    val title: (MiniButton) -> String = { language[when (it) {
        MiniButton.Next -> InterfaceLabel.NextTrack
        MiniButton.Previous -> InterfaceLabel.PreviousTrack
        MiniButton.None -> InterfaceLabel.MiniNone
        MiniButton.Queue -> InterfaceLabel.Queue
    }] }
    val caption: (MiniText) -> String = { language[when (it) {
        MiniText.Artist -> InterfaceLabel.MiniArtist
        MiniText.Album -> InterfaceLabel.MiniAlbum
        MiniText.Both -> InterfaceLabel.MiniBoth
        MiniText.Hidden -> InterfaceLabel.MiniHidden
    }] }
    Column(Modifier.fillMaxWidth().phonePanel(panel, card)) {
        MiniRow(language[InterfaceLabel.MiniCover]) {
            ListeningSwitch(layout.artwork, { prefs.setMini(layout.copy(artwork = it)) },
                Modifier.semantics { contentDescription = language[InterfaceLabel.MiniCover] })
        }
        HorizontalDivider(color = line)
        MiniRow(language[InterfaceLabel.MiniSecondary], picker = true) {
            PhoneChoice(language[InterfaceLabel.MiniSecondary], MiniText.entries, layout.secondary, caption) { prefs.setMini(layout.copy(secondary = it)) }
        }
        HorizontalDivider(color = line)
        MiniRow(language[InterfaceLabel.MiniProgress]) {
            ListeningSwitch(layout.progress, { prefs.setMini(layout.copy(progress = it)) },
                Modifier.semantics { contentDescription = language[InterfaceLabel.MiniProgress] })
        }
        for (before in listOf(true, false)) {
            val label = if (before) language[InterfaceLabel.MiniBefore] else language[InterfaceLabel.MiniAfter]
            HorizontalDivider(color = line)
            MiniRow(label, picker = true) {
                PhoneChoice(label, MiniButton.entries, if (before) layout.before else layout.after, title) {
                    prefs.setMini(layout.placing(before, it))
                }
            }
        }
    }
    PhoneRestore(language[InterfaceLabel.RestoreMini]) { prefs.setMini(MiniLayout()) }
}
