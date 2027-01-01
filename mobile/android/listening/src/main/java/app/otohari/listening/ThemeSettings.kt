package app.otohari.listening

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.ContentScale
import app.otohari.playback.LibraryPlayer
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.otohari.core.*
import app.otohari.playback.PlaybackPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal val LocalDeviceStyle = staticCompositionLocalOf<ThemeDraft?> { null }
internal val LocalTelevision = staticCompositionLocalOf { false }
internal val LocalRolePalette = staticCompositionLocalOf<Palette?> { null }
internal val headingInk: Color @Composable get() = LocalRolePalette.current?.let { rgb(it.heading) } ?: lime

@Composable
internal fun statusColors(tone: StatusTone?): Pair<Color, Color>? =
    LocalRolePalette.current?.statuses?.let { pairs -> tone?.let { pairs[it] } }?.let {
        rgb(it.background) to rgb(it.foreground)
    }

// Text and free-standing icons use primary. Only a filled action gets this pair.
internal val actionFill: Color @Composable get() = MaterialTheme.colorScheme.tertiary
internal val actionInk: Color @Composable get() = MaterialTheme.colorScheme.onTertiary
internal val lime: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val ink: Color @Composable get() = MaterialTheme.colorScheme.background
internal val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val panel: Color @Composable get() = MaterialTheme.colorScheme.surface
internal val lettering: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val warning: Color @Composable get() = MaterialTheme.colorScheme.error

internal val LocalImmersivePlayer = compositionLocalOf { false }

@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(actionFill, actionInk),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val target = if (LocalTelevision.current) modifier else modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
    Button(onClick, target, enabled, shape, colors,
        border = if (enabled) LocalRolePalette.current?.actionEdge?.let { BorderStroke(1.dp, rgb(it)) } else null,
        contentPadding = contentPadding, content = content)
}

@Composable
fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(phoneRaised, lettering),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    if (LocalTelevision.current) {
        OutlinedButton(onClick, modifier, enabled, shape, contentPadding = contentPadding, content = content)
    } else {
        val target = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        Button(
            onClick = onClick,
            modifier = target,
            enabled = enabled,
            shape = shape,
            colors = colors,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            contentPadding = contentPadding,
            content = content,
        )
    }
}

@Composable
fun ListeningSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = if (LocalTelevision.current) SwitchDefaults.colors() else SwitchDefaults.colors(
        checkedTrackColor = actionFill, checkedThumbColor = actionInk,
        uncheckedTrackColor = phoneRaised, uncheckedThumbColor = muted,
        uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant)
    Switch(checked, onCheckedChange, modifier, enabled = enabled, colors = colors)
}

@Composable
internal fun DraftCheck(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    if (LocalTelevision.current) ListeningSwitch(checked, onCheckedChange, enabled = enabled)
    else Checkbox(checked, onCheckedChange, enabled = enabled, colors = CheckboxDefaults.colors(
        checkedColor = actionFill, checkmarkColor = actionInk, uncheckedColor = muted))
}

@Composable
internal fun phoneChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = phoneRaised, labelColor = lettering, selectedContainerColor = actionFill,
    selectedLabelColor = actionInk, selectedLeadingIconColor = actionInk, selectedTrailingIconColor = actionInk)

@Composable
fun phoneSegmentColors() = SegmentedButtonDefaults.colors(
    activeContainerColor = actionFill, activeContentColor = actionInk,
    inactiveContainerColor = phoneRaised, inactiveContentColor = lettering,
    activeBorderColor = MaterialTheme.colorScheme.outlineVariant,
    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant)

internal fun rgb(value: Int) = Color(value or 0xff000000.toInt())

@Composable
internal fun ListeningTheme(player: LibraryPlayer?, surface: ArtworkSurface, foreground: Boolean, content: @Composable () -> Unit) =
    ListeningTheme(player, surface, foreground, false, content)

@Composable
internal fun ListeningTheme(player: LibraryPlayer?, surface: ArtworkSurface, foreground: Boolean, television: Boolean, content: @Composable () -> Unit) {
    val prefs = player?.preferences
    val theme = prefs?.theme?.collectAsState()?.value ?: DeviceTheme()
    val mode = surface.finish.scope(prefs?.artworkScope?.collectAsState()?.value ?: ArtworkScope.Off)
    val art = currentTheme(player, surface, mode, foreground)
    val glass = art?.blur?.takeIf { mode.glass }
    val dark = isSystemInDarkTheme()
    val base = remember(theme, dark, television) { if (television) theme.resolve(dark) else theme.phonePalette(dark) }
    if (!television && prefs != null) {
        val context = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(base) { PhoneLauncher.sync(context, base) }
    }
    val palette = surface.finish.palette ?: (if (mode.glass) art?.theme?.glass else art?.theme?.colors) ?: base
    val needle = !television && prefs?.needleStyle?.collectAsState()?.value == true
    WithPalette(palette, theme.custom) {
        CompositionLocalProvider(LocalNeedleStyle provides needle, LocalTelevision provides television, LocalCoverPlayer provides player,
            LocalCoverAlbum provides surface.album, LocalDeviceStyle provides theme.custom,
            LocalImmersivePlayer provides surface.immersive,
            LocalPlayerBackground provides (glass != null || surface.finish.palette != null)) {
            Box(Modifier.fillMaxSize().background(ink)) {
                if (glass != null) {
                    // The shared artwork is already downsampled. Apply extra softness only to that layer.
                    val style = prefs?.interfaceAppearance?.collectAsState()?.value
                    val radius = style?.takeIf { it.surface == PanelSurface.Blur }?.blur ?: 0
                    Image(glass.asImageBitmap(), null, Modifier.matchParentSize().blur(radius.dp), contentScale = ContentScale.FillBounds)
                } else FinishBackground(surface.finish)
                if (needle && !surface.immersive && surface.finish == app.otohari.core.PlayerFinish.Theme) {
                    Spacer(Modifier.matchParentSize().halftone(actionFill, if (palette.dark) .4f else .28f))
                }
                content()
            }
        }
    }
}

@Composable
internal fun WithPalette(palette: Palette?, style: ThemeDraft? = null, content: @Composable () -> Unit) {
    if (palette == null) {
        content()
        return
    }
    val scheme = remember(palette) {
        val base = if (palette.dark) darkColorScheme() else lightColorScheme()
        val accent = rgb(palette.accent)
        val canvas = rgb(palette.canvas)
        val text = rgb(palette.text)
        val surface = rgb(palette.surface)
        val raised = rgb(palette.raised)
        // Sliders and tonal controls otherwise inherit Material's purple container.
        val track = lerp(surface, rgb(palette.muted), .28f)
        base.copy(primary = accent, onPrimary = rgb(palette.onAccent), secondary = accent, onSecondary = rgb(palette.onAccent),
            tertiary = rgb(palette.action), onTertiary = rgb(palette.onAction),
            background = canvas, onBackground = text, surface = surface, onSurface = text,
            surfaceVariant = surface, onSurfaceVariant = rgb(palette.muted), surfaceTint = accent,
            primaryContainer = surface, onPrimaryContainer = accent, outline = rgb(palette.muted),
            secondaryContainer = track, onSecondaryContainer = text,
            tertiaryContainer = raised, onTertiaryContainer = text,
            outlineVariant = rgb(palette.edge),
            surfaceContainerLowest = canvas, surfaceContainerLow = canvas, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised)
    }
    val typography = remember(style?.typeface) {
        val normal = Typography()
        val face = themeFont(style?.typeface)
        if (style == null) normal else normal.copy(
            bodyLarge = normal.bodyLarge.copy(fontFamily = face),
            bodyMedium = normal.bodyMedium.copy(fontFamily = face),
            bodySmall = normal.bodySmall.copy(fontFamily = face),
            titleLarge = normal.titleLarge.copy(fontFamily = face),
            titleMedium = normal.titleMedium.copy(fontFamily = face),
            labelLarge = normal.labelLarge.copy(fontFamily = face))
    }
    MaterialTheme(colorScheme = scheme, typography = typography) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground, LocalRolePalette provides palette, content = content)
    }
}

@Composable
internal fun BoxScope.FinishBackground(finish: PlayerFinish) {
    when (finish) {
        PlayerFinish.Graphite, PlayerFinish.Silver -> {
            val metal = if (finish == PlayerFinish.Silver) {
                Brush.linearGradient(listOf(Color(0xffaeb6b7), Color(0xffd5d9d6), Color(0xffadb4b4), Color(0xffc5cbca)))
            } else Brush.radialGradient(listOf(Color(0xff454a4b), Color(0xff292d30), Color(0xff202426)))
            Box(Modifier.matchParentSize().background(metal))
            Image(painterResource(R.drawable.satin_grain), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alpha = .10f)
        }
        PlayerFinish.Walnut -> {
            Image(painterResource(R.drawable.walnut_veneer), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alpha = .65f)
            Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(0x10ffddb0), Color(0x22000000)))))
        }
        else -> Unit
    }
}

@Composable
internal fun ThemeSettings(session: DroppedNeedle.Session, prefs: PlaybackPreferences, expired: () -> Unit,
                          standalone: Boolean, edit: (ThemeDraft) -> Unit) {
    val selectedTheme by prefs.theme.collectAsState()
    val saved by prefs.profileTheme.collectAsState()
    val custom by prefs.customTheme.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val language = LocalLanguage.current.active
    var previews by remember { mutableStateOf(false) }
    var community by remember(session, standalone, expanded) { mutableStateOf(false) }
    if (standalone) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PhoneSettingTitle(language[InterfaceLabel.Theme]) }
            if (!community) IconButton(onClick = { previews = !previews }) {
                Icon(painterResource(if (previews) R.drawable.oh_list else R.drawable.oh_layout_grid),
                    if (previews) language[InterfaceLabel.ThemeShowMenu] else language[InterfaceLabel.ThemeShowPreviews], tint = lettering)
            }
        }
    } else {
        Key(if (expanded) language[InterfaceLabel.Close] + " · " + language[InterfaceLabel.Theme]
            else language[InterfaceLabel.Theme] + " · " + selectedTheme.title, expanded) { expanded = !expanded }
        if (!expanded) return
    }
    val dark = isSystemInDarkTheme()
    var importing by remember(session) { mutableStateOf(false) }
    var notice by remember(session) { mutableStateOf("") }
    val scope by prefs.artworkScope.collectAsState()
    if (!standalone) {
        Text(language[InterfaceLabel.ThemeImportHint], color = muted)
        Text(language[InterfaceLabel.ThemeArtwork])
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ArtworkScope.entries.forEach { option ->
                Key(option.label(language), scope == option) { prefs.setArtworkScope(option) }
            }
        }
        Text(language[InterfaceLabel.ThemeBase], color = muted)
    }
    val options = ThemePreset.entries.map { DeviceTheme(it) } + listOfNotNull(saved, custom)
    fun choose(option: DeviceTheme) {
        importing = false
        notice = ""
        prefs.setTheme(option)
    }
    ThemeLibrary(prefs, television = !standalone, cancelImport = { importing = false; notice = "" },
        onBrowse = { community = it }) { copies ->
        if (standalone && !previews) {
            val choices = (options + copies.map { it.theme } + selectedTheme).distinctBy { it.key }
            PhoneChoice(language[InterfaceLabel.ThemeBase], choices, selectedTheme, { option ->
                copies.firstOrNull { it.theme == option }?.let { "Saved · " + it.name }
                    ?: if (option.custom == null) option.title else "Custom · " + option.title
            }, preview = { ThemeSwatch(it.phonePalette(dark)) }) {
                importing = false
                notice = ""
                prefs.selectTheme(it)
            }
        }
        else ThemePreviews(options, selectedTheme, dark, ::choose)
    }
    if (community) return
    val following by prefs.followsTheme.collectAsState()
    fun editTheme() {
        importing = false
        edit(ThemeDraft.from(selectedTheme, dark, phone = standalone))
    }
    fun toggleImport() { importing = !importing; notice = "" }
    val importLabel = if (importing) language[InterfaceLabel.ThemeCancelImport] else language[InterfaceLabel.ThemeImport]
    if (standalone) {
        val needle by prefs.needleStyle.collectAsState()
        Row(Modifier.fillMaxWidth().toggleable(needle, role = androidx.compose.ui.semantics.Role.Switch,
            onValueChange = prefs::setNeedleStyle).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("DroppedNeedle style", color = lettering, fontWeight = FontWeight.SemiBold)
                Text("Printed headings, halftone, paper track lists and vinyl sleeves. Keeps your theme’s colors.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
            }
            ListeningSwitch(needle, null)
        }
        PhoneAppIconSettings(selectedTheme.phonePalette(dark))
        Text(language[InterfaceLabel.ThemeArtwork], Modifier.semantics { heading() }, color = lettering, fontWeight = FontWeight.SemiBold)
        PhoneChoice(language[InterfaceLabel.ThemeArtwork], ArtworkScope.entries, scope, { it.label(language) }, prefs::setArtworkScope)
        if (scope != ArtworkScope.Off) Text(language[InterfaceLabel.ThemeArtworkFallback],
            color = muted, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(language[InterfaceLabel.FollowAccountTheme], Modifier.weight(1f), color = lettering)
            ListeningSwitch(following, {
                importing = false
                notice = ""
                prefs.followTheme(it)
            }, Modifier.semantics { contentDescription = language[InterfaceLabel.FollowAccountTheme] })
        }
        if (!following) ThemeAction(importLabel, R.drawable.oh_download, ::toggleImport)
    } else {
        Key(language[InterfaceLabel.ThemeEditShare], click = ::editTheme)
        Key(language[InterfaceLabel.FollowAccountTheme], following) {
            importing = false
            notice = ""
            prefs.followTheme(!following)
        }
        if (!following) Key(importLabel, click = ::toggleImport)
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (standalone) ThemeAction(language[InterfaceLabel.ThemeEditShare], R.drawable.oh_pencil, ::editTheme)
    if (standalone && !session.offlineOnly) {
        val scope = rememberCoroutineScope()
        var flames by remember(session) { mutableStateOf<AlbumFlameSetting?>(null) }
        var flameSaving by remember(session) { mutableStateOf(false) }
        var flameMessage by remember(session) { mutableStateOf("") }
        LaunchedEffect(session) {
            flameMessage = ""
            flames = try { session.albumFlameSetting() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired(); null }
            catch (_: Exception) { flameMessage = "Couldn’t load popular track flames."; null }
        }
        if (flames != null || flameMessage.isNotEmpty()) {
            val card = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 14).dp)
            Spacer(Modifier.height(4.dp))
            Column(
                Modifier.fillMaxWidth().phonePanel(panel, card).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Popular track flames",
                    Modifier.semantics { heading() },
                    color = lettering,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Use ListenBrainz play counts to highlight tracks in OtoHari and DN web.",
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
                if (flameMessage.isNotEmpty()) {
                    Text(flameMessage, color = muted, style = MaterialTheme.typography.bodySmall)
                }
                flames?.let { current ->
                    PhoneChoice("Popular track flames", AlbumFlameSetting.entries, current, { it.title }) { next ->
                        if (next != current && !flameSaving) {
                            flameSaving = true
                            flameMessage = ""
                            scope.launch {
                                try {
                                    session.saveAlbumFlameSetting(current, next)
                                    flames = next
                                } catch (e: CancellationException) { throw e }
                                catch (_: SessionExpired) { expired() }
                                catch (_: AnswerChanged) {
                                    flames = runCatching { session.albumFlameSetting() }.getOrNull()
                                    flameMessage = "Flames changed on another device. Refresh to see the latest setting."
                                } catch (_: Exception) {
                                    flameMessage = "Couldn’t save popular track flames. Try again."
                                } finally { flameSaving = false }
                            }
                        }
                    }
                }
            }
        }
    }
    if (importing) LaunchedEffect(session) {
        try {
            val copy = session.profileTheme(dark)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (copy == null) notice = language[InterfaceLabel.ThemeInvalid]
            else {
                prefs.setTheme(copy)
                notice = language[InterfaceLabel.ThemeApplied].replace("{theme}", copy.title)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { notice = language[InterfaceLabel.ThemeLoadFailed] }
        importing = false
    }
}

@Composable
private fun ThemeSwatch(colors: Palette) {
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.size(24.dp).testTag("Theme swatch").clip(shape).border(1.dp, muted.copy(alpha = .4f), shape)) {
        Row {
            Spacer(Modifier.size(12.dp).background(rgb(colors.canvas)))
            Spacer(Modifier.size(12.dp).background(rgb(colors.raised)))
        }
        Row {
            Spacer(Modifier.size(12.dp).background(rgb(colors.text)))
            Spacer(Modifier.size(12.dp).background(rgb(colors.action)))
        }
    }
}

@Composable
private fun ThemeAction(label: String, icon: Int, run: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    TextButton(onClick = run, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).phonePanel(panel, shape),
        shape = shape, colors = ButtonDefaults.textButtonColors(contentColor = lettering),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        Icon(painterResource(icon), null, Modifier.size(19.dp))
        Text(label, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
        if (icon == R.drawable.oh_pencil) Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
private fun ThemePreviews(options: List<DeviceTheme>, selectedTheme: DeviceTheme, dark: Boolean,
                          choose: (DeviceTheme) -> Unit) {
    for (pair in options.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in pair) {
                val active = selectedTheme == option
                val colors = if (LocalTelevision.current) option.resolve(dark) else option.phonePalette(dark)
                var focus by remember { mutableStateOf(false) }
                Surface(onClick = { choose(option) },
                    modifier = Modifier.weight(1f).onFocusChanged { focus = it.isFocused }.semantics { selected = active },
                    shape = RoundedCornerShape(12.dp), color = if (focus) actionFill else panel,
                    contentColor = if (focus) actionInk else lettering,
                    border = BorderStroke(if (active) 2.dp else 1.dp,
                        if (active) lime else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))) {
                    Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemeScene(colors, option.custom)
                        Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (option.custom == null) option.title else "Custom · " + option.title, Modifier.weight(1f))
                            if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(20.dp))
                        }
                    }
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun ThemeScene(colors: Palette, style: ThemeDraft?) {
    val face = themeFont(style?.typeface)
    val radius = ((style?.corners ?: 12) / 2).dp
    val accent = rgb(colors.accent)
    val canvas = rgb(colors.canvas)
    val gap = ((style?.spacing ?: 12) / 2).dp
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}
        .background(canvas, RoundedCornerShape(10.dp)).padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(gap)) {
        Text("Home", fontFamily = face, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = rgb(colors.heading))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (pair in listOf(accent to rgb(colors.raised), rgb(colors.muted) to canvas, rgb(colors.surface) to accent)) {
                Box(Modifier.weight(1f).height(36.dp).background(
                    Brush.linearGradient(listOf(pair.first, pair.second)), RoundedCornerShape(radius)))
            }
        }
        Row(Modifier.fillMaxWidth().background(rgb(colors.surface), RoundedCornerShape(radius)).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Daylight", fontFamily = face, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                    color = rgb(colors.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Mira", fontFamily = face, fontSize = 11.sp, color = rgb(colors.muted), maxLines = 1)
            }
            Text("▶", Modifier.background(rgb(colors.action), RoundedCornerShape(radius)).padding(5.dp),
                fontSize = 11.sp, color = rgb(colors.onAction))
        }
    }
}
