package app.otohari.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.SmartFadeAction
import app.otohari.playback.SmartFadeKind
import app.otohari.playback.SmartFadeSummary
import app.otohari.playback.StreamInfo
import app.otohari.playback.UsbDacState
import app.otohari.playback.playbackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalOpenSetting = staticCompositionLocalOf<((SettingsTopic) -> Unit)?> { null }

private enum class SignalTone { Lossless, Enhanced, Standard }

private enum class SignalStep { SourceFile, Delivery, Processing, SmartFades, Output }

private val signalAmber = Color(0xFFF0B44C)

@Composable
private fun SignalTone.dotColor(): Color = when (this) {
    SignalTone.Lossless -> lime
    SignalTone.Enhanced -> signalAmber
    SignalTone.Standard -> muted
}

@Composable
private fun SignalPill(label: String, tone: SignalTone) {
    val accent = tone.dotColor()
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (tone == SignalTone.Standard) phoneRaised else accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, if (tone == SignalTone.Standard) muted.copy(alpha = 0.35f) else accent.copy(alpha = 0.6f))
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            color = if (tone == SignalTone.Standard) muted else accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

@Composable
private fun SignalStageNode(
    title: String,
    tone: SignalTone,
    badge: String?,
    last: Boolean,
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val dot = tone.dotColor()
    val rowModifier = Modifier
        .fillMaxWidth()
        .height(IntrinsicSize.Min)
        .clip(RoundedCornerShape(10.dp))
        .let { base ->
            if (onClick != null) {
                base.clickable(role = Role.Button, onClickLabel = clickLabel ?: title, onClick = onClick)
            } else base
        }
        .padding(horizontal = 4.dp, vertical = 2.dp)
    Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(20.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = 4.dp).size(16.dp), contentAlignment = Alignment.Center) {
                if (tone != SignalTone.Standard) {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(dot.copy(alpha = 0.22f)))
                }
                Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
            }
            if (!last) {
                Box(Modifier.padding(top = 4.dp, bottom = 2.dp).width(1.5.dp).weight(1f).background(muted.copy(alpha = 0.32f)))
            }
        }
        Column(Modifier.weight(1f).padding(bottom = if (last) 2.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (badge != null) SignalPill(badge, tone)
                if (onClick != null) {
                    Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(15.dp), tint = muted)
                }
            }
            content()
        }
    }
}

/** Pull file metadata only when requested. Never attach the current decoder to another song. */
@Composable
internal fun SignalPath(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, current: Boolean, phoneMenu: Boolean = false) {
    var expanded by remember(track.id) { mutableStateOf(false) }
    val label = if (current) {
        if (expanded) InterfaceLabel.SignalHide else InterfaceLabel.SignalPath
    } else if (expanded) InterfaceLabel.SignalHideQuality else InterfaceLabel.SignalQuality
    MenuAction(!phoneMenu, R.drawable.oh_audio_lines, LocalLanguage.current.active[label], expanded) { expanded = !expanded }
    if (expanded) SignalDetails(session, player, track, current)
}

@Composable
internal fun QualityBadge(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, active: Boolean, television: Boolean) {
    SignalShortcut(session, player, track, television) { open, show ->
        var focused by remember { mutableStateOf(false) }
        val stream = currentStream(player, track, active && !open)
        Box(Modifier.fillMaxSize().onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = LocalLanguage.current.active[InterfaceLabel.SignalPath], role = Role.Button, onClick = show),
            contentAlignment = Alignment.Center) {
            Text(stream?.format?.ifBlank { null } ?: LocalLanguage.current.active[InterfaceLabel.SignalQuality], color = if (focused) lime else muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun SignalShortcut(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, television: Boolean,
                            button: @Composable (open: Boolean, show: () -> Unit) -> Unit) {
    val occurrence by player.occurrence.collectAsState()
    var open by remember(occurrence) { mutableStateOf(false) }
    button(open) { open = true }
    if (!open) return
    val close = { open = false }
    val title = LocalLanguage.current.active[InterfaceLabel.SignalPath]
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(session, track, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), player.downloads)
            Column(Modifier.weight(1f)) {
                Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
                if (subtitle.isNotEmpty()) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (television) {
        ReportDialog(title, close, television = true) {
            header()
            SignalDetails(session, player, track, current = true, dismiss = close, television = true)
        }
    } else {
        SignalPathSheet(title = title, close = close) {
            header()
            SignalDetails(session, player, track, current = true, dismiss = close, television = false)
        }
    }
}

@Composable
private fun SignalPathSheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val language = LocalLanguage.current.active
    val scroll = rememberScrollState()
    Dialog(onDismissRequest = close) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = panel,
            border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 20.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        Modifier.weight(1f),
                        color = lettering,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = close) {
                        Icon(
                            painterResource(R.drawable.oh_x),
                            contentDescription = language[InterfaceLabel.Close],
                            tint = muted
                        )
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(end = 8.dp).verticalScroll(scroll),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun ReportDialog(title: String, close: () -> Unit, television: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(scroll), content = content) },
        confirmButton = {
            // The report is read-only. Allow a remote to scroll it without losing Close.
            // The dialog can start in touch mode even when the TV remote opened it.
            val target = if (television) Modifier.focusProperties { canFocus = true } else Modifier
            Box(target.focusRequester(focus).onPreviewKeyEvent {
                val direction = when (it.key) {
                    Key.DirectionDown -> 1
                    Key.DirectionUp -> -1
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) scroll.dispatchRawDelta(direction * scroll.viewportSize * .7f)
                true
            }) { Key(LocalLanguage.current.active[InterfaceLabel.Close], click = close) }
            LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
        })
}

@Composable
private fun currentStream(player: LibraryPlayer, track: Track, active: Boolean): StreamInfo? {
    val token by player.occurrence.collectAsState()
    val route = player.speakers?.state?.collectAsState()?.value?.generation
    var stream by remember(player, track.id, token, route) { mutableStateOf(player.streamInfo.takeIf { player.current?.id == track.id }) }
    LaunchedEffect(player, track.id, token, active, route) {
        while (active) {
            stream = player.streamInfo.takeIf { player.current?.id == track.id }
            delay(1000)
        }
    }
    return stream
}

@Composable
private fun DeliveryDetails(stream: StreamInfo) {
    val language = LocalLanguage.current.active
    stream.delivery?.let { delivery ->
        Text(language[InterfaceLabel.SignalProfile] + " · " + language.signalValue(delivery.profile), color = muted)
        Text(language[InterfaceLabel.SignalRequested] + " · " + language.signalValue(delivery.requested), color = muted)
        delivery.response?.let { Text(language[InterfaceLabel.SignalResponse] + " · " + language.signalValue(it), color = muted) }
    }
}

@Composable
private fun SignalDetails(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, current: Boolean,
                          dismiss: (() -> Unit)? = null, television: Boolean = LocalTelevision.current) {
    val context = LocalContext.current
    val offline by player.preferences.offlineOnly.collectAsState()
    val language = LocalLanguage.current.active
    val openSetting = LocalOpenSetting.current
    var source by remember(session, track, offline, language) { mutableStateOf(language[InterfaceLabel.SignalChecking]) }
    var trackReport by remember(session, track, offline) { mutableStateOf<TrackReport?>(null) }
    var sourceFromLibrary by remember(session, track, offline) { mutableStateOf(false) }
    var activeStep by remember(track.id) { mutableStateOf<SignalStep?>(null) }
    LaunchedEffect(session, track, offline, language) {
        val saved = player.downloads?.downloaded(listOf(track.id))?.firstOrNull()
        val remote = try { session.trackReport(track, saved) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        val remoteAudio = remote?.audio?.takeIf { it.isNotBlank() }
        // The decoder may be playing a transcode. Only library tags describe the original file.
        if (remoteAudio != null) {
            trackReport = remote
            sourceFromLibrary = true
            source = remoteAudio
        } else {
            val localReport = TrackReport(track, saved)
            trackReport = localReport
            sourceFromLibrary = false
            source = localReport.audio.takeIf { it.isNotEmpty() }?.let { it + " · " + language[InterfaceLabel.SignalMetadata] }
                ?: language[InterfaceLabel.AppUnavailable]
        }
        if (!offline && !session.offlineOnly) {
            val details = try { session.audioAnalysis(track.id).summary(language) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { "" }
            if (details.isNotEmpty()) source += "\n" + details
        }
    }
    val sourceLossless = trackReport?.fidelity?.isLossless == true
    val sourceHiRes = trackReport?.fidelity == SignalFidelity.HiRes
    val sourceTone = if (sourceLossless) SignalTone.Lossless else SignalTone.Standard
    val sourceBadge = when {
        sourceHiRes -> "HI-RES"
        sourceLossless -> "LOSSLESS"
        else -> null
    }
    if (!current) {
        SignalStageNode(
            title = language[InterfaceLabel.SignalFile],
            tone = sourceTone,
            badge = sourceBadge,
            last = true,
            onClick = { activeStep = SignalStep.SourceFile }
        ) {
            Text(source, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (activeStep == SignalStep.SourceFile) {
            SourceFileStepDialog(
                track = track,
                source = source,
                report = trackReport,
                fromLibrary = sourceFromLibrary,
                badge = sourceBadge,
                tone = sourceTone,
                sizeText = trackReport?.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) },
                close = { activeStep = null }
            )
        }
        return
    }
    val speaker = player.speakers?.state?.collectAsState()?.value?.destination
    if (speaker != null) {
        val limit by player.preferences.smartFade.collectAsState()
        val stream = currentStream(player, track, true)
        SignalStageNode(
            title = language[InterfaceLabel.SignalFile],
            tone = sourceTone,
            badge = sourceBadge,
            last = false,
            onClick = { activeStep = SignalStep.SourceFile }
        ) {
            Text(source, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (limit > 0) {
            SignalStageNode(
                title = language[InterfaceLabel.SmartFades],
                tone = SignalTone.Standard,
                badge = null,
                last = false,
                onClick = { activeStep = SignalStep.SmartFades }
            ) {
                Text(language[InterfaceLabel.FadeExternal], color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        SignalStageNode(
            title = language[InterfaceLabel.SignalSpeaker],
            tone = SignalTone.Standard,
            badge = "CAST",
            last = true,
            onClick = { activeStep = SignalStep.Output }
        ) {
            Text(speaker, color = lettering, style = MaterialTheme.typography.bodyMedium)
            stream?.let {
                Text(language.signalValue(it.source), color = muted, style = MaterialTheme.typography.bodySmall)
                DeliveryDetails(it)
                Text(language[InterfaceLabel.SignalReceiver] + " · " + it.format, color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Text(language[InterfaceLabel.SignalDecoding], color = muted, style = MaterialTheme.typography.bodySmall)
        }
        when (activeStep) {
            SignalStep.SourceFile -> SourceFileStepDialog(
                track = track,
                source = source,
                report = trackReport,
                fromLibrary = sourceFromLibrary,
                badge = sourceBadge,
                tone = sourceTone,
                sizeText = trackReport?.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) },
                close = { activeStep = null }
            )
            SignalStep.SmartFades -> SmartFadeFallbackDialog(
                statusText = language[InterfaceLabel.FadeExternal],
                detail = "Audio is routed to \"$speaker\", where the network receiver manages playback timing directly.",
                close = { activeStep = null }
            )
            SignalStep.Output -> OutputStepDialog(
                deviceName = speaker,
                outputFormat = stream?.format,
                cast = true,
                castSource = stream?.source?.let(language::signalValue),
                usbDac = UsbDacState(),
                openDsp = null,
                close = { activeStep = null }
            )
            else -> Unit
        }
        return
    }
    val eq by player.preferences.equalizer.collectAsState()
    val dsp by player.preferences.dsp.collectAsState()
    val usbDac by player.usbDacState.collectAsState()
    val stream = currentStream(player, track, true)
    val speed by player.preferences.speed.collectAsState()
    val parametric by player.preferences.parametric.collectAsState()
    val settings = remember(player, stream, eq, dsp, parametric) {
        val configured = player.preferences.effectiveSound(eq, dsp, parametric)
        stream?.signalSettings(configured) ?: configured.copy(enabled = false, parametric = null)
    }
    val phase by player.smartFadeStatus.collectAsState()
    val fadeSummary by player.smartFadeSummary.collectAsState()

    val converted = stream?.converted == true
    val fidelity = stream?.fidelity ?: SignalFidelity.Unknown
    val streamLossless = !converted && fidelity.isLossless
    val deliveryTone = if (streamLossless) SignalTone.Lossless else SignalTone.Standard
    val deliveryBadge = when {
        converted -> "CONVERTED"
        stream?.local == true -> "LOCAL"
        streamLossless && stream?.original == true -> "DIRECT"
        else -> null
    }
    val bitPerfectBypass = usbDac.bitPerfectActive
    val hasSpeed = kotlin.math.abs(speed - 1f) > 0.01f
    val hasRg = settings.gain != ReplayGain.Off
    val hasCrossfeed = settings.effectiveCrossfeed != CrossfeedMode.Off
    val hasBalance = kotlin.math.abs(settings.balance) >= 0.01f
    val dspActive = !bitPerfectBypass && (settings.hasActiveDsp || hasSpeed)
    val processingTone = if (dspActive) SignalTone.Enhanced else SignalTone.Lossless
    val processingBadge = when {
        bitPerfectBypass -> "BIT-PERFECT"
        dspActive -> "ENHANCED"
        else -> "BYPASSED"
    }
    val overallTone = when {
        !streamLossless -> SignalTone.Standard
        dspActive -> SignalTone.Enhanced
        else -> SignalTone.Lossless
    }
    val overallLabel = when {
        overallTone == SignalTone.Lossless && bitPerfectBypass && fidelity == SignalFidelity.HiRes -> "Hi-Res Bit-Perfect"
        overallTone == SignalTone.Lossless && bitPerfectBypass -> "Bit-Perfect"
        overallTone == SignalTone.Lossless && fidelity == SignalFidelity.HiRes -> language[InterfaceLabel.AlbumHiRes]
        overallTone == SignalTone.Lossless -> language[InterfaceLabel.AlbumLossless]
        overallTone == SignalTone.Enhanced -> "Enhanced"
        converted -> "Converted"
        fidelity == SignalFidelity.Unknown -> language[InterfaceLabel.SignalPlayback]
        else -> "Standard"
    }

    // Overall path quality pill banner
    val summaryDetail = when {
        converted -> "Server stream"
        fidelity == SignalFidelity.Unknown -> language[InterfaceLabel.SignalFormat]
        bitPerfectBypass -> usbDac.deviceName ?: "USB DAC direct"
        overallTone == SignalTone.Enhanced -> "DSP active"
        stream?.local == true -> language[InterfaceLabel.PinDeviceOnly]
        stream?.original != true -> language[InterfaceLabel.SignalDN]
        overallTone == SignalTone.Lossless -> "Direct lossless"
        else -> "Direct stream"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(12.dp),
        color = phoneRaised,
        border = BorderStroke(1.dp, overallTone.dotColor().copy(alpha = 0.35f))
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(overallTone.dotColor()))
            Text(overallLabel, color = if (overallTone == SignalTone.Standard) lettering else overallTone.dotColor(),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(summaryDetail, color = muted,
                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    // Connected vertical signal chain: tap any step to inspect its details.
    SignalStageNode(
        title = language[InterfaceLabel.SignalFile],
        tone = sourceTone,
        badge = sourceBadge,
        last = false,
        onClick = { activeStep = SignalStep.SourceFile }
    ) {
        Text(source, color = muted, style = MaterialTheme.typography.bodySmall)
    }
    val deliveryTitle = stream?.source?.let(language::signalValue) ?: language[InterfaceLabel.SignalPlayback]
    SignalStageNode(
        title = deliveryTitle,
        tone = deliveryTone,
        badge = deliveryBadge,
        last = false,
        onClick = { activeStep = SignalStep.Delivery }
    ) {
        Text(stream?.format?.takeIf { it.isNotBlank() } ?: language[InterfaceLabel.SignalFormat], color = muted, style = MaterialTheme.typography.bodySmall)
        if (stream != null) DeliveryDetails(stream)
    }
    SignalStageNode(
        title = language[InterfaceLabel.SignalProcessing],
        tone = processingTone,
        badge = processingBadge,
        last = false,
        onClick = { activeStep = SignalStep.Processing }
    ) {
        if (bitPerfectBypass) {
            Text("Bypassed for USB DAC bit-perfect output", color = lime, style = MaterialTheme.typography.bodySmall)
        } else {
            Text(language[InterfaceLabel.Speed] + " · " + speedLabel(speed), color = muted, style = MaterialTheme.typography.bodySmall)
            val equalizerLabel = when {
                settings.parametric != null -> InterfaceLabel.PeakTitle
                settings.hasActiveEqualizer -> InterfaceLabel.SignalEnabled
                else -> InterfaceLabel.SignalDisabled
            }
            Text(language[InterfaceLabel.SignalEqualizer] + " · " + language[equalizerLabel], color = muted, style = MaterialTheme.typography.bodySmall)
            Text(language[InterfaceLabel.SignalGain] + " · " + language.signalValue(settings.gain.name), color = muted, style = MaterialTheme.typography.bodySmall)
            if (hasRg) {
                val rgModifiers = buildList {
                    if (settings.replayGainPreampDb != 0f) add("RG ${formatDbSigned(settings.replayGainPreampDb)}")
                    if (settings.untaggedPreampDb != 0f) add("Untagged ${formatDbSigned(settings.untaggedPreampDb)}")
                    if (settings.preventClipping) add("Limiter")
                }
                if (rgModifiers.isNotEmpty()) {
                    Text(rgModifiers.joinToString(" · "), color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (hasCrossfeed) {
                Text("Crossfeed · ${settings.effectiveCrossfeed.title}", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (settings.monoDownmix) {
                Text("Mono downmix · On", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (hasBalance) {
                Text("L/R balance · ${formatBalanceLabel(settings.balance)}", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (settings.skipSilence) {
                Text("Silence skip · ${settings.silenceThresholdDb.toInt()} dB / ${settings.silenceMinMs} ms", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    phase?.let { reason ->
        val summary = fadeSummary
        val fadeTone = when (summary?.kind) {
            SmartFadeKind.BeatMatch, SmartFadeKind.SmoothOverlap, SmartFadeKind.SilenceTrim -> SignalTone.Lossless
            SmartFadeKind.Checking, SmartFadeKind.Waiting -> SignalTone.Enhanced
            else -> SignalTone.Standard
        }
        val fadeBadge = when (summary?.kind) {
            SmartFadeKind.BeatMatch -> "BEAT"
            SmartFadeKind.SmoothOverlap -> SmartFadeSummary.formatMs(summary.overlapMs).uppercase()
            SmartFadeKind.SilenceTrim -> "SPLICE"
            SmartFadeKind.NoMatch -> "CLEAN CUT"
            SmartFadeKind.Excluded -> "PRESERVED"
            SmartFadeKind.Failed -> "SKIPPED"
            SmartFadeKind.Checking -> "SCANNING"
            SmartFadeKind.Waiting -> "WAITING"
            null -> null
        }
        SignalStageNode(
            title = language[InterfaceLabel.SmartFades],
            tone = fadeTone,
            badge = fadeBadge,
            last = false,
            onClick = { activeStep = SignalStep.SmartFades },
            clickLabel = language[if (summary?.hasPlan == true) InterfaceLabel.FadePlanInspect else InterfaceLabel.FadePlanWhy]
        ) {
            Text(language[reason], color = muted, style = MaterialTheme.typography.bodySmall)
            if (summary != null) {
                Text(
                    summary.headline,
                    color = if (summary.hasPlan) lime else lettering,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (summary.hasPlan) FontWeight.SemiBold else FontWeight.Medium
                )
                if (summary.toTitle.isNotBlank()) {
                    Text(
                        "${language[InterfaceLabel.FadePlanNext]} · ${summary.toTitle}",
                        color = muted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
    val outputTone = when {
        usbDac.bitPerfectActive -> SignalTone.Lossless
        usbDac.exclusiveRequested && usbDac.connected -> SignalTone.Enhanced
        streamLossless -> SignalTone.Lossless
        else -> SignalTone.Standard
    }
    val outputBadge = when {
        usbDac.bitPerfectActive -> "BIT-PERFECT"
        usbDac.exclusiveRequested && usbDac.connected -> "FALLBACK"
        else -> null
    }
    val outputTitle = when {
        usbDac.connected && !usbDac.deviceName.isNullOrBlank() ->
            language[InterfaceLabel.SignalDetected] + " · " + usbDac.deviceName
        else -> eq.output?.let { language[InterfaceLabel.SignalDetected] + " · " + it.name }
            ?: language[InterfaceLabel.SignalOutput]
    }
    SignalStageNode(
        title = outputTitle,
        tone = outputTone,
        badge = outputBadge,
        last = true,
        onClick = { activeStep = SignalStep.Output }
    ) {
        Text(
            usbDac.formatSummary()?.takeIf { usbDac.connected }
                ?: eq.output?.format?.takeIf { it.isNotBlank() }
                ?: language[InterfaceLabel.SignalOutputFormat],
            color = muted,
            style = MaterialTheme.typography.bodySmall
        )
        val fallback = usbDac.fallbackReason
        Text(
            when {
                usbDac.bitPerfectActive -> "USB DAC direct PCM handoff"
                usbDac.exclusiveRequested && usbDac.connected && !fallback.isNullOrBlank() -> fallback
                else -> language[InterfaceLabel.SignalAndroid]
            },
            color = if (usbDac.bitPerfectActive) lime else muted,
            style = MaterialTheme.typography.bodySmall
        )
    }

    when (activeStep) {
        SignalStep.SourceFile -> SourceFileStepDialog(
            track = track,
            source = source,
            report = trackReport,
            fromLibrary = sourceFromLibrary,
            badge = sourceBadge,
            tone = sourceTone,
            sizeText = trackReport?.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) },
            close = { activeStep = null }
        )
        SignalStep.Delivery -> DeliveryStepDialog(
            title = deliveryTitle,
            stream = stream,
            badge = deliveryBadge,
            tone = deliveryTone,
            converted = converted,
            openQuality = if (!television && openSetting != null) {
                {
                    activeStep = null
                    dismiss?.invoke()
                    openSetting(SettingsTopic.Quality)
                }
            } else null,
            close = { activeStep = null }
        )
        SignalStep.Processing -> ProcessingStepDialog(
            speed = speed,
            settings = settings,
            eqPreset = eq.music,
            outputProfile = eq.output?.name?.takeIf { eq.assigned },
            dspActive = dspActive,
            bitPerfectBypass = bitPerfectBypass,
            badge = processingBadge,
            tone = processingTone,
            openEqualizer = if (!television && openSetting != null) {
                {
                    activeStep = null
                    dismiss?.invoke()
                    openSetting(SettingsTopic.Equalizer)
                }
            } else null,
            openDsp = if (!television && openSetting != null) {
                {
                    activeStep = null
                    dismiss?.invoke()
                    openSetting(SettingsTopic.Gain)
                }
            } else null,
            close = { activeStep = null }
        )
        SignalStep.SmartFades -> {
            val summary = fadeSummary
            if (summary != null) {
                SmartFadePlanDialog(
                    summary = summary,
                    close = { activeStep = null },
                    openSettings = if (!television && openSetting != null) {
                        {
                            activeStep = null
                            dismiss?.invoke()
                            openSetting(SettingsTopic.Fades)
                        }
                    } else null
                )
            } else {
                SmartFadeFallbackDialog(
                    statusText = phase?.let { language[it] } ?: language[InterfaceLabel.SmartFades],
                    detail = "Smart Fade analyzes the outgoing outro and incoming intro to trim silence or crossfade smoothly.",
                    close = { activeStep = null }
                )
            }
        }
        SignalStep.Output -> OutputStepDialog(
            deviceName = usbDac.deviceName?.takeIf { usbDac.connected } ?: eq.output?.name ?: language[InterfaceLabel.SignalOutput],
            outputFormat = usbDac.formatSummary()?.takeIf { usbDac.connected } ?: eq.output?.format?.takeIf { it.isNotBlank() },
            cast = false,
            castSource = null,
            usbDac = usbDac,
            openDsp = if (!television && openSetting != null) {
                {
                    activeStep = null
                    dismiss?.invoke()
                    openSetting(SettingsTopic.Gain)
                }
            } else null,
            close = { activeStep = null }
        )
        null -> Unit
    }
}

internal class TrackDetailsAction(val television: Boolean, private val show: () -> Unit) : () -> Unit {
    override fun invoke() = show()
}

// Keep the selected file stable if playback advances while the listener reads.
@Composable
internal fun trackDetailsAction(session: DroppedNeedle.Session, player: LibraryPlayer, song: Track, television: Boolean): TrackDetailsAction {
    var selected by remember(session) { mutableStateOf<Track?>(null) }
    selected?.let { track ->
        ReportDialog(LocalLanguage.current.active[InterfaceLabel.SignalTrackDetails], { selected = null }, television) { TrackFacts(session, player, track, television) }
    }
    return TrackDetailsAction(television) { selected = song }
}

@Composable
private fun Fact(label: String, value: String?, icon: Int? = null) {
    if (value == null) return
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(18.dp), tint = muted)
        Text(label, Modifier.weight(0.46f), color = muted)
        Text(value, Modifier.weight(0.54f), textAlign = TextAlign.End)
    }
}

@Composable
private fun TrackFacts(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, television: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = player.downloads?.status?.collectAsState()?.value
    val saved = remember(storage?.songs, track.id) { storage?.songs?.find { it.track.id == track.id } }
    val offline by player.preferences.offlineOnly.collectAsState()
    var loaded by remember(session, track, saved, offline) { mutableStateOf<TrackReport?>(null) }
    var checking by remember(session, track, saved, offline) { mutableStateOf(!session.offlineOnly) }
    var canCurate by remember(session, track, offline) { mutableStateOf(false) }
    var sharedRemoval by remember(session, track.id) { mutableStateOf<SharedRemoval?>(null) }
    var confirmRemove by remember(track.id) { mutableStateOf(false) }
    var removing by remember(track.id) { mutableStateOf(false) }
    var removedReceipt by remember(track.id) { mutableStateOf<RemovalReceipt?>(null) }
    var removalMessage by remember(track.id) { mutableStateOf("") }
    var showCredits by remember(track.id) { mutableStateOf(false) }
    LaunchedEffect(session, track, saved, offline) {
        if (!session.offlineOnly) {
            loaded = try { session.trackReport(track, saved?.track) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            if (!television) {
                canCurate = try { session.libraryPermissions().canCurate }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
            }
        }
        checking = false
    }
    val info = loaded ?: remember(track, saved) { TrackReport(track, saved?.track) }
    val occurrence by player.occurrence.collectAsState()
    val current = remember(player, occurrence, track.id) { player.current?.id == track.id }
    val stream = if (current) currentStream(player, track, true) else null
    val language = LocalLanguage.current.active
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Cover(session, track, Modifier.size(if (television) 64.dp else 52.dp), player.downloads)
        Text(track.title, Modifier.weight(1f), style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
    }
    if (loaded == null) Text(language[when {
        session.offlineOnly -> InterfaceLabel.SongLocal
        checking -> InterfaceLabel.SignalChecking
        else -> InterfaceLabel.SongLocalFallback
    }], color = muted)
    val plays by produceState<Long?>(null, session, track.id, offline) {
        value = try { session.serverPlays(track) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    Spacer(Modifier.height(12.dp))
    Heading(language[InterfaceLabel.SignalFile])
    Fact(language[InterfaceLabel.SongProvider], "DroppedNeedle", R.drawable.oh_library_big)
    if (storage?.ready == true) {
        Fact(language[InterfaceLabel.SongOffline], saved?.playbackSource?.let(language::signalValue)
            ?: language[InterfaceLabel.SongNotSaved], R.drawable.oh_download)
    }
    Fact(language[InterfaceLabel.SongFileSize], info.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) }, R.drawable.oh_hard_drive)
    Fact(language[InterfaceLabel.SongDeviceSize], saved?.takeIf { storage?.ready == true }?.let {
        android.text.format.Formatter.formatFileSize(context, it.bytes)
    }, R.drawable.oh_smartphone)
    val duration = info.duration?.let { (it * 1000).toLong() } ?: player.duration.takeIf { current && it > 0 }
    if (duration != null || info.audio.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Heading(language[InterfaceLabel.SongFormat])
        Fact(language[InterfaceLabel.SongLength], duration?.let { TimelineOptions(showElapsed = false).stamp(0, it) }, R.drawable.oh_timer)
        Fact(language[InterfaceLabel.SongCodec], info.codec, R.drawable.oh_disc_3)
        Fact(language[InterfaceLabel.AudioBitrate], info.bitrate?.let { "$it kbps" }, R.drawable.oh_gauge)
        Fact(language[InterfaceLabel.SongRate], info.sampleRate?.let { "$it Hz" }, R.drawable.oh_audio_lines)
        Fact(language[InterfaceLabel.SongDepth], info.depth?.let { "$it-bit" }, R.drawable.oh_sliders_horizontal)
        Fact(language[InterfaceLabel.SongChannels], info.channels?.toString(), R.drawable.oh_headphones)
    }
    if (info.hasCredits || plays != null) {
        Spacer(Modifier.height(12.dp))
        Heading(language[InterfaceLabel.SongMetadata])
        Fact(language[InterfaceLabel.MiniArtist], info.artist, R.drawable.oh_user_round)
        Fact(language[InterfaceLabel.MiniAlbum], info.album, R.drawable.oh_disc_3)
        Fact(language[InterfaceLabel.SongAlbumArtist], info.albumArtist, R.drawable.oh_users_round)
        Fact(language[InterfaceLabel.PinGenre], info.genre, R.drawable.oh_tags)
        Fact(language[InterfaceLabel.SortPlays], plays?.toString(), R.drawable.oh_chart_no_axes_combined)
        Fact(language[InterfaceLabel.SongYear], info.year?.toString(), R.drawable.oh_calendar_days)
        Fact(language[InterfaceLabel.SongDisc], info.disc?.toString(), R.drawable.oh_disc_3)
        Fact(language[InterfaceLabel.PinTrack], info.number?.toString(), R.drawable.oh_list_music)
        Fact(language[InterfaceLabel.SongAdded], info.added?.let {
            java.text.DateFormat.getDateInstance().format(java.util.Date((it * 1000).toLong()))
        }, R.drawable.oh_calendar_plus)
    }
    Spacer(Modifier.height(10.dp))
    if (television) {
        Key(language[InterfaceLabel.SongCredits]) { showCredits = true }
    } else {
        SecondaryButton(onClick = { showCredits = true }, modifier = Modifier.fillMaxWidth()) {
            Text(language[InterfaceLabel.SongCredits])
        }
    }
    if (showCredits) {
        TrackCreditsDialog(
            session = session,
            track = track,
            fallbackInfo = info,
            television = television,
            close = { showCredits = false }
        )
    }
    if (stream != null) {
        Spacer(Modifier.height(12.dp))
        Heading(LocalLanguage.current.active[InterfaceLabel.SignalCurrent])
        SignalShortcut(session, player, track, television) { _, show ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = LocalLanguage.current.active[InterfaceLabel.SignalOpen], onClick = show)
                .padding(vertical = 8.dp)) {
                Fact(language.signalValue(stream.source), stream.format.ifBlank { LocalLanguage.current.active[InterfaceLabel.SignalFormat] })
                Text(LocalLanguage.current.active[InterfaceLabel.SignalPath], color = lime)
            }
        }
    }
    if (!television && !session.offlineOnly && canCurate) {
        Spacer(Modifier.height(14.dp))
        Heading("Library file management")
        if (removalMessage.isNotEmpty()) Text(removalMessage, color = lime)
        val receipt = removedReceipt
        if (receipt == null) {
            Key(if (removing) "Removing…" else "Remove file from DN library…") {
                if (!removing) { sharedRemoval = null; confirmRemove = true }
            }
        } else if (receipt.removalId != null) {
            Key(if (removing) "Restoring…" else "Put back") {
                if (removing) return@Key
                removing = true
                scope.launch {
                    try {
                        removalMessage = try {
                            val msg = session.putBackRemoval(receipt)
                            removedReceipt = null
                            msg
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { "Couldn’t restore file from recycle bin. Check DroppedNeedle." }
                    } finally { removing = false }
                }
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { if (!removing) confirmRemove = false },
            title = { Text(if (sharedRemoval == null) "Remove file from DN library?" else "Remove from other people’s libraries?") },
            text = {
                Text(
                    (if (sharedRemoval != null) "Other listeners have this song. Removing it also takes it out of their libraries. " else "") +
                    "Moves “${track.title}” (${info.codec ?: track.format ?: "audio"}) to DroppedNeedle’s recycle bin for everyone on this server. " +
                        "This is separate from offline downloads on this device, and you can put the file back right after or from DroppedNeedle."
                )
            },
            dismissButton = { Key("Cancel") { confirmRemove = false } },
            confirmButton = {
                Key(if (sharedRemoval == null) "Move to recycle bin" else "Remove for everyone") {
                    if (removing) return@Key
                    val confirmation = sharedRemoval
                    sharedRemoval = null
                    confirmRemove = false
                    removing = true
                    removalMessage = ""
                    scope.launch {
                        try {
                            val receipt = session.removeLibraryTrack(track, confirmation)
                            removedReceipt = receipt
                            removalMessage = receipt.message
                        } catch (e: CancellationException) { throw e }
                          catch (e: SharedRemoval) {
                              if (e.canConfirm) { sharedRemoval = e; confirmRemove = true }
                              else removalMessage = "Other listeners have this song. Only an administrator can remove it."
                          }
                          catch (_: Exception) { removalMessage = "Couldn’t remove file (it may have changed on DroppedNeedle). Reopen to check." }
                        finally { removing = false }
                    }
                }
            },
        )
    }
}

private val signalSky = Color(0xFF6BCBFF)

@Composable
private fun SmartFadePlanDialog(
    summary: SmartFadeSummary,
    close: () -> Unit,
    openSettings: (() -> Unit)?
) {
    val language = LocalLanguage.current.active
    val scroll = rememberScrollState()
    val tone = when (summary.kind) {
        SmartFadeKind.BeatMatch, SmartFadeKind.SmoothOverlap, SmartFadeKind.SilenceTrim -> SignalTone.Lossless
        SmartFadeKind.Checking, SmartFadeKind.Waiting -> SignalTone.Enhanced
        else -> SignalTone.Standard
    }
    val modeLabel = when (summary.kind) {
        SmartFadeKind.BeatMatch -> language[InterfaceLabel.FadeModeBeat]
        SmartFadeKind.SmoothOverlap -> language[InterfaceLabel.FadeModeOverlap]
        SmartFadeKind.SilenceTrim -> language[InterfaceLabel.FadeModeSplice]
        SmartFadeKind.NoMatch -> language[InterfaceLabel.FadeModeClean]
        SmartFadeKind.Waiting -> language[InterfaceLabel.FadeModeWaiting]
        SmartFadeKind.Checking -> language[InterfaceLabel.FadeModeScanning]
        SmartFadeKind.Excluded -> language[InterfaceLabel.FadeModePreserved]
        SmartFadeKind.Failed -> language[InterfaceLabel.FadeModeFallback]
    }
    val pillLabel = when (summary.kind) {
        SmartFadeKind.BeatMatch -> "BEAT MATCH"
        SmartFadeKind.SmoothOverlap -> "OVERLAP"
        SmartFadeKind.SilenceTrim -> "SILENCE TRIM"
        SmartFadeKind.NoMatch -> "CLEAN CUT"
        SmartFadeKind.Waiting -> "WAITING"
        SmartFadeKind.Checking -> "SCANNING"
        SmartFadeKind.Excluded -> "PRESERVED"
        SmartFadeKind.Failed -> "SKIPPED"
    }

    AlertDialog(
        onDismissRequest = close,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(language[InterfaceLabel.FadePlanTitle], Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                SignalPill(pillLabel, tone)
            }
        },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Outgoing -> Incoming track pair card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = phoneRaised,
                    border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(lime))
                            Column(Modifier.weight(1f)) {
                                Text(language[InterfaceLabel.FadePlanOutgoing].uppercase(), color = muted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                Text(summary.fromTitle, color = lettering, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (summary.fromArtist.isNotBlank()) {
                                    Text(summary.fromArtist, color = muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(muted.copy(alpha = 0.18f)))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(signalSky))
                            Column(Modifier.weight(1f)) {
                                Text(language[InterfaceLabel.FadePlanIncoming].uppercase(), color = muted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                Text(summary.toTitle, color = lettering, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (summary.toArtist.isNotBlank()) {
                                    Text(summary.toArtist, color = muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                // Dual-track crossfade visual diagram
                if (summary.tailBins.isNotEmpty() && summary.headBins.isNotEmpty()) {
                    SmartFadeWaveformPlot(summary)
                }

                // Plain-English explanation & decision
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = phoneRaised,
                    border = BorderStroke(1.dp, tone.dotColor().copy(alpha = 0.28f))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(summary.headline, color = if (summary.hasPlan) lime else lettering, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(summary.explanation, color = muted, style = MaterialTheme.typography.bodySmall)
                        val reason = summary.decisionReason?.takeIf { it.isNotBlank() && it != summary.detail && it != summary.explanation }
                        if (reason != null) {
                            Text(reason, color = lettering, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                // Metrics breakdown
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val actionLabel = when (summary.action) {
                        SmartFadeAction.Crossfade -> "Crossfade overlap"
                        SmartFadeAction.SilenceTrim -> "Silence trim + splice"
                        SmartFadeAction.Gapless -> "Gapless / normal"
                        SmartFadeAction.Pending -> "Pending"
                        SmartFadeAction.Bypassed -> "Preserved / bypassed"
                        SmartFadeAction.Unavailable -> "Fallback"
                    }
                    Fact(language[InterfaceLabel.FadePlanMode], "$modeLabel ($actionLabel)")
                    if (summary.overlapMs > 0) {
                        Fact(language[InterfaceLabel.FadePlanOverlap], SmartFadeSummary.formatMs(summary.overlapMs))
                    } else if (summary.kind == SmartFadeKind.NoMatch) {
                        Fact(language[InterfaceLabel.FadePlanOverlap], "0 ms (gapless)")
                    }
                    if (summary.tailSilenceMs > 0 || summary.hasPlan) {
                        Fact(language[InterfaceLabel.FadePlanTailTrim], SmartFadeSummary.formatMs(summary.tailSilenceMs))
                    }
                    if (summary.headSilenceMs > 0 || summary.hasPlan) {
                        Fact(language[InterfaceLabel.FadePlanHeadTrim], SmartFadeSummary.formatMs(summary.headSilenceMs))
                    }
                    if (summary.tailSoftMs > 0 || summary.headSoftMs > 0) {
                        val tailPart = if (summary.tailSoftMs > 0) SmartFadeSummary.formatMs(summary.tailSoftMs) else "—"
                        val headPart = if (summary.headSoftMs > 0) SmartFadeSummary.formatMs(summary.headSoftMs) else "—"
                        Fact(language[InterfaceLabel.FadePlanSoftEdges], "$tailPart / $headPart")
                    }
                    if (summary.hasPlan && (summary.fadeOutMs > 0 || summary.fadeInMs > 0)) {
                        Fact(language[InterfaceLabel.FadePlanRamps], "${SmartFadeSummary.formatMs(summary.fadeOutMs)} / ${SmartFadeSummary.formatMs(summary.fadeInMs)}")
                    }
                    Fact(language[InterfaceLabel.FadePlanCap], SmartFadeSummary.formatMs(summary.limitMs))
                    if (summary.gainReference != null) {
                        Fact(language[InterfaceLabel.SignalGain], summary.gainReference)
                    } else if (summary.tailGainDb != null || summary.headGainDb != null) {
                        val outDb = summary.tailGainDb?.let { String.format(java.util.Locale.US, "%+.1f dB", it) } ?: "—"
                        val inDb = summary.headGainDb?.let { String.format(java.util.Locale.US, "%+.1f dB", it) } ?: "—"
                        Fact(language[InterfaceLabel.FadePlanReplayGain], "$outDb → $inDb")
                    }
                    if (!summary.analysisSource.isNullOrBlank()) {
                        Fact("Edge source", summary.analysisSource)
                    }
                }

                if (openSettings != null) {
                    SecondaryButton(
                        onClick = openSettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(language[InterfaceLabel.FadePlanSettings])
                    }
                }
            }
        },
        confirmButton = {
            Key(language[InterfaceLabel.Close], click = close)
        }
    )
}

@Composable
private fun SmartFadeWaveformPlot(summary: SmartFadeSummary) {
    val language = LocalLanguage.current.active
    val tailColor = lime
    val headColor = signalSky
    val trimColor = muted.copy(alpha = 0.28f)
    val overlapFill = signalAmber.copy(alpha = 0.16f)
    val overlapStroke = signalAmber.copy(alpha = 0.7f)
    val dividerColor = muted.copy(alpha = 0.22f)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = phoneRaised,
        border = BorderStroke(1.dp, muted.copy(alpha = 0.25f))
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(language[InterfaceLabel.FadePlanEnvelope].uppercase(), color = muted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                Text(
                    if (summary.overlapMs > 0) SmartFadeSummary.formatMs(summary.overlapMs) else language[InterfaceLabel.FadePlanGapless],
                    color = if (summary.overlapMs > 0) signalAmber else muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
            }
            Canvas(Modifier.fillMaxWidth().height(104.dp)) {
                val binMs = summary.binMs.coerceAtLeast(50)
                val tailLenMs = summary.tailBins.size * binMs
                val headLenMs = summary.headBins.size * binMs
                val tailEndMs = (tailLenMs - summary.tailSilenceMs).coerceAtLeast(0)
                val overlapStartMs = (tailEndMs - summary.overlapMs).coerceAtLeast(0)
                val headOriginMs = overlapStartMs - summary.headSilenceMs
                val minMs = minOf(0, headOriginMs)
                val maxMs = maxOf(tailLenMs, headOriginMs + headLenMs)
                val totalMs = (maxMs - minMs).coerceAtLeast(1000).toFloat()

                fun xAt(ms: Int): Float = ((ms - minMs) / totalMs) * size.width

                val midY = size.height / 2f
                val laneHeight = midY - 6.dp.toPx()

                // Overlap highlight zone
                val overlapLeft = xAt(overlapStartMs)
                val overlapRight = xAt(tailEndMs)
                if (summary.overlapMs > 0 && overlapRight > overlapLeft) {
                    drawRoundRect(
                        color = overlapFill,
                        topLeft = Offset(overlapLeft, 0f),
                        size = Size(overlapRight - overlapLeft, size.height),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawLine(overlapStroke, Offset(overlapLeft, 0f), Offset(overlapLeft, size.height), strokeWidth = 1.dp.toPx())
                    drawLine(overlapStroke, Offset(overlapRight, 0f), Offset(overlapRight, size.height), strokeWidth = 1.dp.toPx())
                } else {
                    drawLine(overlapStroke, Offset(overlapLeft, 0f), Offset(overlapLeft, size.height), strokeWidth = 1.dp.toPx())
                }

                // Center divider between Outgoing (top) and Incoming (bottom)
                drawLine(dividerColor, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.dp.toPx())

                val rawBarW = (binMs / totalMs) * size.width
                val barW = (rawBarW * 0.72f).coerceAtLeast(1.5f)

                // Outgoing bars (top lane, growing up from center divider)
                summary.tailBins.forEachIndexed { i, amp ->
                    val binStart = i * binMs
                    val x = xAt(binStart)
                    val trimmed = binStart >= tailEndMs
                    val h = (amp.coerceIn(0.05f, 1f) * laneHeight).coerceAtLeast(2f)
                    drawRoundRect(
                        color = if (trimmed) trimColor else tailColor.copy(alpha = if (binStart >= overlapStartMs) 0.9f else 0.75f),
                        topLeft = Offset(x, midY - 2.dp.toPx() - h),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }

                // Incoming bars (bottom lane, growing down from center divider)
                summary.headBins.forEachIndexed { i, amp ->
                    val binStart = headOriginMs + i * binMs
                    val x = xAt(binStart)
                    val skipped = i * binMs < summary.headSilenceMs
                    val h = (amp.coerceIn(0.05f, 1f) * laneHeight).coerceAtLeast(2f)
                    drawRoundRect(
                        color = if (skipped) trimColor else headColor.copy(alpha = if (binStart <= tailEndMs) 0.9f else 0.75f),
                        topLeft = Offset(x, midY + 2.dp.toPx()),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }

                // Smooth fade-out & fade-in gain curves across the overlap
                if (summary.overlapMs > 0) {
                    val outFadeStart = (tailEndMs - summary.fadeOutMs).coerceAtLeast(overlapStartMs)
                    val outPath = Path().apply {
                        moveTo(xAt(overlapStartMs), 4.dp.toPx())
                        lineTo(xAt(outFadeStart), 4.dp.toPx())
                        val steps = 16
                        for (s in 1..steps) {
                            val u = s.toFloat() / steps
                            val smooth = u * u * (3f - 2f * u)
                            val gain = kotlin.math.cos(smooth * Math.PI / 2.0).toFloat()
                            val px = xAt((outFadeStart + u * (tailEndMs - outFadeStart)).toInt())
                            val py = (midY - 2.dp.toPx()) - gain * (laneHeight - 2.dp.toPx())
                            lineTo(px, py)
                        }
                    }
                    drawPath(outPath, color = tailColor, style = Stroke(width = 1.6.dp.toPx()))

                    val inFadeEnd = (overlapStartMs + summary.fadeInMs).coerceAtMost(tailEndMs)
                    val inPath = Path().apply {
                        moveTo(xAt(overlapStartMs), midY + 2.dp.toPx())
                        val steps = 16
                        for (s in 1..steps) {
                            val u = s.toFloat() / steps
                            val smooth = u * u * (3f - 2f * u)
                            val gain = kotlin.math.sin(smooth * Math.PI / 2.0).toFloat()
                            val px = xAt((overlapStartMs + u * (inFadeEnd - overlapStartMs)).toInt())
                            val py = (midY + 2.dp.toPx()) + gain * (laneHeight - 2.dp.toPx())
                            lineTo(px, py)
                        }
                        lineTo(xAt(tailEndMs), midY + laneHeight)
                    }
                    drawPath(inPath, color = headColor, style = Stroke(width = 1.6.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(tailColor))
                    Text(language[InterfaceLabel.FadePlanOutgoing], color = muted, fontSize = 10.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(headColor))
                    Text(language[InterfaceLabel.FadePlanIncoming], color = muted, fontSize = 10.sp)
                }
                if (summary.tailSilenceMs > 0 || summary.headSilenceMs > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(trimColor))
                        Text(language[InterfaceLabel.FadePlanTrimmed], color = muted, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalStepDialog(
    title: String,
    badge: String?,
    tone: SignalTone,
    headline: String,
    explanation: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    val language = LocalLanguage.current.active
    val scroll = rememberScrollState()
    AlertDialog(
        onDismissRequest = close,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (badge != null) SignalPill(badge, tone)
            }
        },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = phoneRaised,
                    border = BorderStroke(1.dp, tone.dotColor().copy(alpha = 0.28f))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(headline, color = if (tone == SignalTone.Lossless) lime else lettering,
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(explanation, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                content()
            }
        },
        confirmButton = {
            Key(language[InterfaceLabel.Close], click = close)
        }
    )
}

@Composable
private fun SourceFileStepDialog(
    track: Track,
    source: String,
    report: TrackReport?,
    fromLibrary: Boolean,
    badge: String?,
    tone: SignalTone,
    sizeText: String?,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    val headline = report?.codec ?: source
    val explanation = if (fromLibrary) {
        "Original master file stored on DroppedNeedle before any streaming conversion, DSP, or device output resampling."
    } else {
        "Master file details from local metadata saved with this track."
    }
    SignalStepDialog(
        title = language[InterfaceLabel.SignalFile],
        badge = badge,
        tone = tone,
        headline = headline,
        explanation = explanation,
        close = close
    ) {
        Fact(language[InterfaceLabel.PinTrack], track.title)
        if (track.artist.isNotBlank()) Fact(language[InterfaceLabel.MiniArtist], track.artist)
        if (track.album.isNotBlank()) Fact(language[InterfaceLabel.MiniAlbum], track.album)
        Fact(language[InterfaceLabel.SongFormat], source)
        Fact(language[InterfaceLabel.SongFileSize], sizeText)
        Fact(language[InterfaceLabel.SongRate], report?.sampleRate?.let { "$it Hz" })
        Fact(language[InterfaceLabel.SongDepth], report?.depth?.let { "$it-bit" })
        Fact(language[InterfaceLabel.AudioBitrate], report?.bitrate?.let { "$it kbps" })
    }
}

@Composable
private fun DeliveryStepDialog(
    title: String,
    stream: StreamInfo?,
    badge: String?,
    tone: SignalTone,
    converted: Boolean,
    openQuality: (() -> Unit)?,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    val headline = stream?.format?.takeIf { it.isNotBlank() } ?: title
    val explanation = when {
        converted -> "DroppedNeedle transcoded this track on the fly to match your active streaming quality profile."
        stream?.local == true -> "Audio is read directly from this device's offline storage or playback cache without using network data."
        stream?.original == true -> "Audio bytes are streamed directly from the original file without server-side transcoding."
        else -> language[InterfaceLabel.SignalFormat]
    }
    SignalStepDialog(
        title = title,
        badge = badge,
        tone = tone,
        headline = headline,
        explanation = explanation,
        close = close
    ) {
        if (stream != null) {
            Fact(language[InterfaceLabel.SignalPlayback], language.signalValue(stream.source))
            if (stream.format.isNotBlank()) Fact(language[InterfaceLabel.SongFormat], stream.format)
            stream.delivery?.let { delivery ->
                Fact(language[InterfaceLabel.SignalProfile], language.signalValue(delivery.profile))
                Fact(language[InterfaceLabel.SignalRequested], language.signalValue(delivery.requested))
                delivery.response?.let { Fact(language[InterfaceLabel.SignalResponse], language.signalValue(it)) }
            }
        }
        if (openQuality != null) {
            SecondaryButton(onClick = openQuality, modifier = Modifier.fillMaxWidth()) {
                Text(language[InterfaceLabel.Quality])
            }
        }
    }
}

@Composable
private fun ProcessingStepDialog(
    speed: Float,
    settings: SoundSettings,
    eqPreset: String?,
    outputProfile: String?,
    dspActive: Boolean,
    bitPerfectBypass: Boolean,
    badge: String?,
    tone: SignalTone,
    openEqualizer: (() -> Unit)?,
    openDsp: (() -> Unit)?,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    val headline = when {
        bitPerfectBypass -> "USB bit-perfect bypass"
        dspActive -> "Active DSP chain"
        else -> "Bit-transparent bypass"
    }
    val explanation = when {
        bitPerfectBypass -> "USB DAC exclusive bit-perfect mode is active. Software EQ, ReplayGain, preamp, crossfeed, mono, balance, and silence skipping are bypassed so decoded PCM reaches the DAC untouched."
        dspActive -> "Decoded PCM is processed in floating-point precision through enabled DSP stages (EQ, ReplayGain/preamp, crossfeed, mono, balance, headroom limiter, or silence skipping) before output."
        else -> "Speed is 1.0× with all software DSP stages off, so decoded samples pass directly to the output stage untouched."
    }
    SignalStepDialog(
        title = language[InterfaceLabel.SignalProcessing],
        badge = badge,
        tone = tone,
        headline = headline,
        explanation = explanation,
        close = close
    ) {
        Fact(language[InterfaceLabel.Speed], speedLabel(speed))
        Fact(
            language[InterfaceLabel.SignalEqualizer],
            if (settings.hasActiveEqualizer && !bitPerfectBypass) {
                val calibration = (outputProfile ?: eqPreset)?.takeIf { settings.enabled && it.isNotBlank() }
                val detail = listOfNotNull(calibration, settings.parametric?.let { language[InterfaceLabel.PeakTitle] })
                    .joinToString(" · ").ifBlank { null }
                if (detail != null) "${language[InterfaceLabel.SignalEnabled]} · $detail" else language[InterfaceLabel.SignalEnabled]
            } else if (bitPerfectBypass && settings.hasActiveEqualizer) "Bypassed (USB bit-perfect)" else language[InterfaceLabel.SignalDisabled]
        )
        Fact(
            language[InterfaceLabel.SignalGain],
            if (bitPerfectBypass && settings.gain != ReplayGain.Off) "Bypassed (${language.signalValue(settings.gain.name)})"
            else language.signalValue(settings.gain.name)
        )
        Fact("Tagged preamp", formatDbSigned(settings.replayGainPreampDb))
        Fact("Untagged preamp", formatDbSigned(settings.untaggedPreampDb))
        Fact("Clipping limiter", if (settings.preventClipping) "Peak tag + soft-knee" else "Off")
        Fact(
            "Crossfeed",
            when {
                bitPerfectBypass && settings.crossfeed != CrossfeedMode.Off -> "Bypassed (USB bit-perfect)"
                settings.monoDownmix && settings.crossfeed != CrossfeedMode.Off -> "Bypassed (Mono)"
                else -> settings.effectiveCrossfeed.title
            }
        )
        Fact("Mono downmix", if (settings.monoDownmix) (if (bitPerfectBypass) "Bypassed (USB)" else "On") else "Off")
        Fact("L/R balance", formatBalanceLabel(settings.balance))
        Fact(
            "Silence skipping",
            if (settings.skipSilence) {
                if (bitPerfectBypass) "Bypassed (USB)"
                else "${settings.silenceThresholdDb.toInt()} dB · ${settings.silenceMinMs} ms"
            } else "Off"
        )
        if (openDsp != null) {
            SecondaryButton(onClick = openDsp, modifier = Modifier.fillMaxWidth()) {
                Text("Audio processing (DSP)")
            }
        }
        if (openEqualizer != null) {
            SecondaryButton(onClick = openEqualizer, modifier = Modifier.fillMaxWidth()) {
                Text(language[InterfaceLabel.SignalEqualizer])
            }
        }
    }
}

@Composable
private fun SmartFadeFallbackDialog(
    statusText: String,
    detail: String,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    SignalStepDialog(
        title = language[InterfaceLabel.SmartFades],
        badge = null,
        tone = SignalTone.Standard,
        headline = statusText,
        explanation = detail,
        close = close
    )
}

@Composable
private fun OutputStepDialog(
    deviceName: String,
    outputFormat: String?,
    cast: Boolean,
    castSource: String?,
    usbDac: UsbDacState,
    openDsp: (() -> Unit)?,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    val headline = when {
        usbDac.bitPerfectActive -> outputFormat ?: "Bit-perfect USB DAC handoff"
        else -> outputFormat ?: language[if (cast) InterfaceLabel.SignalDecoding else InterfaceLabel.SignalOutputFormat]
    }
    val explanation = when {
        cast -> language[InterfaceLabel.SignalDecoding]
        usbDac.bitPerfectActive -> "Direct PCM handoff to ${usbDac.deviceName ?: "USB DAC"} is active without software DSP resampling."
        usbDac.exclusiveRequested && usbDac.connected && !usbDac.fallbackReason.isNullOrBlank() ->
            "USB bit-perfect mode fell back to standard Android audio routing: ${usbDac.fallbackReason}"
        else -> language[InterfaceLabel.SignalAndroid]
    }
    val badge = when {
        cast -> "CAST"
        usbDac.bitPerfectActive -> "BIT-PERFECT"
        usbDac.exclusiveRequested && usbDac.connected -> "FALLBACK"
        else -> null
    }
    val tone = when {
        usbDac.bitPerfectActive -> SignalTone.Lossless
        usbDac.exclusiveRequested && usbDac.connected -> SignalTone.Enhanced
        else -> SignalTone.Standard
    }
    SignalStepDialog(
        title = language[if (cast) InterfaceLabel.SignalSpeaker else InterfaceLabel.SignalOutput],
        badge = badge,
        tone = tone,
        headline = headline,
        explanation = explanation,
        close = close
    ) {
        Fact(language[if (cast) InterfaceLabel.SignalSpeaker else InterfaceLabel.SignalDetected], deviceName)
        if (castSource != null) Fact(language[InterfaceLabel.SignalPlayback], castSource)
        Fact(language[InterfaceLabel.SongFormat], outputFormat ?: language[InterfaceLabel.SignalOutputFormat])
        if (!cast && usbDac.connected) {
            Fact(
                "USB bit-perfect",
                when {
                    usbDac.bitPerfectActive -> "Active"
                    usbDac.exclusiveRequested -> "Fallback"
                    else -> "Off"
                }
            )
            usbDac.fallbackReason?.takeIf { usbDac.exclusiveRequested && !usbDac.bitPerfectActive }?.let { reason ->
                Fact("Fallback reason", reason)
            }
            if (usbDac.sampleRateHz > 0) Fact("Sample rate", "${usbDac.sampleRateHz} Hz")
            if (usbDac.bitDepth > 0) Fact("Bit depth", "${usbDac.bitDepth}-bit")
        }
        if (!cast && openDsp != null) {
            SecondaryButton(onClick = openDsp, modifier = Modifier.fillMaxWidth()) {
                Text("Audio processing (DSP)")
            }
        }
    }
}
