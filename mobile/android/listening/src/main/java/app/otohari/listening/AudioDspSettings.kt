package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.CrossfeedMode
import app.otohari.core.InterfaceLabel
import app.otohari.core.ReplayGain
import app.otohari.playback.AudioDspConfig
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.UsbDacState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class LoudnessTarget(
    val title: String,
    val lufsLabel: String,
    val taggedPreampDb: Float,
    val untaggedPreampDb: Float,
    val limiter: Boolean
) {
    Quiet("Quiet", "-18 LUFS", -4f, -6f, true),
    Soft("Soft", "-16 LUFS", -2f, -4f, true),
    Normal("Normal", "-14 LUFS", 0f, -2f, true),
    Loud("Loud", "-11 LUFS", 3f, 0f, true);

    fun matches(dsp: AudioDspConfig): Boolean =
        abs(dsp.replayGainPreampDb - taggedPreampDb) < 0.05f &&
            abs(dsp.untaggedPreampDb - untaggedPreampDb) < 0.05f &&
            dsp.preventClipping == limiter

    companion object {
        fun matching(dsp: AudioDspConfig): LoudnessTarget? =
            entries.firstOrNull { it.matches(dsp) }
    }
}

@Composable
private fun LoudnessTargetSelector(
    dsp: AudioDspConfig,
    television: Boolean,
    onSelect: (LoudnessTarget) -> Unit
) {
    val activePreset = LoudnessTarget.matching(dsp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Loudness target", Modifier.weight(1f), color = lettering)
            Text(
                activePreset?.lufsLabel ?: "Custom",
                color = if (activePreset != null) lime else muted,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
        }
        if (!television) {
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (preset in LoudnessTarget.entries) {
                    val active = activePreset == preset
                    Surface(
                        onClick = { onSelect(preset) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active },
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) actionFill else phoneRaised,
                        contentColor = if (active) actionInk else lettering,
                        border = BorderStroke(
                            1.dp,
                            if (active) actionFill else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                        )
                    ) {
                        Column(
                            Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                preset.title,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold
                            )
                            Text(
                                preset.lufsLabel,
                                maxLines = 1,
                                fontSize = 10.sp,
                                color = if (active) actionInk.copy(alpha = 0.85f) else muted
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (preset in LoudnessTarget.entries) {
                    Key("${preset.title} · ${preset.lufsLabel}", activePreset == preset) {
                        onSelect(preset)
                    }
                }
            }
        }
        Text(
            "Choose a starting volume for songs with and without loudness data. Each preset turns on clipping protection.",
            style = MaterialTheme.typography.bodySmall,
            color = muted
        )
    }
}

internal fun formatBalanceLabel(balance: Float): String {
    if (abs(balance) < 0.01f) return "Center"
    val pct = (abs(balance) * 100f).roundToInt().coerceIn(1, 100)
    return if (balance < 0f) "Left $pct%" else "Right $pct%"
}

internal fun formatDbSigned(db: Float): String {
    val snapped = (db * 2f).roundToInt() / 2f
    return if (abs(snapped) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f dB", snapped)
}

internal fun audioDspSummaryValue(dsp: AudioDspConfig, usb: UsbDacState): String {
    if (usb.bitPerfectActive) return "Bit-perfect"
    val parts = buildList {
        if (dsp.effectiveCrossfeed != CrossfeedMode.Off) add("Crossfeed")
        if (dsp.monoDownmix) add("Mono")
        if (abs(dsp.balance) >= 0.01f) add(formatBalanceLabel(dsp.balance))
        if (dsp.replayGainPreampDb != 0f || dsp.untaggedPreampDb != 0f) add("Preamp")
        if (dsp.skipSilence) add("Skip silence")
        if (dsp.usbExclusiveMode && usb.connected) add("USB fallback")
        else if (dsp.usbExclusiveMode) add("USB ready")
    }
    return if (parts.isEmpty()) "Default" else parts.take(2).joinToString(" · ")
}

@Composable
private fun DspPanel(television: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (!television) {
        StoragePanel(content = content)
    } else {
        Column(
            Modifier.fillMaxWidth().phonePanel(panel, RoundedCornerShape(14.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
private fun DspFactRow(label: String, value: String, highlight: Boolean = false, warn: Boolean = false) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, color = muted)
        Text(
            value,
            Modifier.weight(1f),
            color = when {
                warn -> warning
                highlight -> lime
                else -> lettering
            },
            fontWeight = if (highlight || warn) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = FontFamily.Default,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun DspSliderControl(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    television: Boolean,
    onChange: (Float) -> Unit,
    onStepMinus: () -> Unit,
    onStepPlus: () -> Unit,
    resetLabel: String? = null,
    onReset: (() -> Unit)? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = lettering)
            Text(valueText, color = lime, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        }
        if (!television) {
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = { onChange(it.coerceIn(range.start, range.endInclusive)) },
                valueRange = range,
                modifier = Modifier.fillMaxWidth().ownHorizontalDrag().semantics { contentDescription = title }
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Key("−", click = onStepMinus)
            Key("+", click = onStepPlus)
            if (resetLabel != null && onReset != null) {
                Spacer(Modifier.weight(1f))
                Key(resetLabel, click = onReset)
            }
        }
    }
}

@Composable
internal fun AudioDspSettingsScreen(
    library: LibraryPlayer,
    television: Boolean,
    close: () -> Unit
) {
    val language = LocalLanguage.current.active
    val dsp by library.preferences.dsp.collectAsState()
    val eq by library.preferences.equalizer.collectAsState()
    val usb by library.usbDacState.collectAsState()

    BackHandler { close() }

    Column(Modifier.fillMaxSize()) {
        if (!television) {
            SubpageHeader(
                title = "Audio processing (DSP)",
                backLabel = language[InterfaceLabel.Back],
                back = close,
                eyebrow = language[InterfaceLabel.Settings]
            )
        }
        Column(
            Modifier.weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(top = if (television) 0.dp else 6.dp, bottom = 24.dp + LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (television) {
                Key(language[InterfaceLabel.Back], click = close)
                Heading("Audio DSP & Output")
            } else {
                val output = eq.output?.name ?: "Local playback"
                Text(output + " · " + audioDspSummaryValue(dsp, usb), style = MaterialTheme.typography.titleMedium)
                Text("Balance left and right, blend headphone channels or even out song volumes. Use Equalizer to change bass, vocals or treble.",
                    style = MaterialTheme.typography.bodySmall, color = muted)
            }

        if (usb.bitPerfectActive) {
            DspPanel(television) {
                Text("USB DAC Bit-Perfect Active", color = lime, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Software DSP (EQ, ReplayGain, crossfeed, balance, and silence skipping) is bypassed so PCM reaches ${usb.deviceName ?: "your USB DAC"} untouched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }
        }

        // 5.5 Headphones & channel balance
        DspPanel(television) {
            Text("Headphones & channel balance", color = lime, style = MaterialTheme.typography.titleMedium)

            Text("Headphone crossfeed", color = lettering)
            if (!television) {
                PhoneChoice("Headphone crossfeed", CrossfeedMode.entries, dsp.crossfeed, { it.title }) {
                    library.setDspConfig(dsp.copy(crossfeed = it))
                }
            } else {
                Row(
                    Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (mode in CrossfeedMode.entries) {
                        Key(mode.title, dsp.crossfeed == mode) {
                            library.setDspConfig(dsp.copy(crossfeed = mode))
                        }
                    }
                }
            }
            Text(
                if (dsp.monoDownmix) {
                    "Crossfeed is automatically bypassed while Mono downmix is enabled."
                } else {
                    "Mixes a little of each channel into the other ear. Try this if instruments sound too far apart on headphones."
                },
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            if (!television) {
                DownloadToggle("Mono downmix", dsp.monoDownmix) {
                    library.setDspConfig(dsp.copy(monoDownmix = it))
                }
            } else {
                Key("Mono downmix · " + if (dsp.monoDownmix) "On" else "Off", dsp.monoDownmix) {
                    library.setDspConfig(dsp.copy(monoDownmix = !dsp.monoDownmix))
                }
            }
            Text(
                "Plays the same mix in both ears so you can hear both channels with one earbud.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            DspSliderControl(
                title = "L/R Balance",
                valueText = formatBalanceLabel(dsp.balance),
                value = dsp.balance,
                range = -1f..1f,
                television = television,
                onChange = { raw ->
                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(-1f, 1f)
                    library.setDspConfig(dsp.copy(balance = if (abs(snapped) < 0.025f) 0f else snapped))
                },
                onStepMinus = {
                    val next = (((dsp.balance - 0.05f) * 20f).roundToInt() / 20f).coerceIn(-1f, 1f)
                    library.setDspConfig(dsp.copy(balance = if (abs(next) < 0.025f) 0f else next))
                },
                onStepPlus = {
                    val next = (((dsp.balance + 0.05f) * 20f).roundToInt() / 20f).coerceIn(-1f, 1f)
                    library.setDspConfig(dsp.copy(balance = if (abs(next) < 0.025f) 0f else next))
                },
                resetLabel = if (abs(dsp.balance) >= 0.01f) "Center" else null,
                onReset = { library.setDspConfig(dsp.copy(balance = 0f)) }
            )
        }

        // 5.6 Preamp & ReplayGain Headroom
        DspPanel(television) {
            Text("Volume & ReplayGain", color = lime, style = MaterialTheme.typography.titleMedium)
            if (!television) {
                Text("Track balances individual songs. Album keeps the volume differences within each album.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
                PhoneChoice("ReplayGain", ReplayGain.entries, eq.defaults.gain, { it.name }, library::setReplayGain)
                if (eq.defaults.gain == ReplayGain.Track) {
                    val enabled by library.preferences.measureMissing.collectAsState()
                    DownloadToggle(language[InterfaceLabel.MeasureMissingLoudness], enabled) { library.setMeasureMissing(it) }
                    Text(language[InterfaceLabel.MeasureMissingLoudnessHint], color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (eq.effective.gain == ReplayGain.Off) {
                Text(
                    "ReplayGain is off. Choose Track or Album to hear these volume adjustments.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }

            LoudnessTargetSelector(dsp, television) { preset ->
                library.setDspConfig(
                    dsp.copy(
                        replayGainPreampDb = preset.taggedPreampDb,
                        untaggedPreampDb = preset.untaggedPreampDb,
                        preventClipping = preset.limiter
                    )
                )
            }

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            DspSliderControl(
                title = "ReplayGain preamp (tagged)",
                valueText = formatDbSigned(dsp.replayGainPreampDb),
                value = dsp.replayGainPreampDb,
                range = -12f..12f,
                television = television,
                onChange = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                    library.setDspConfig(dsp.copy(replayGainPreampDb = snapped))
                },
                onStepMinus = {
                    library.setDspConfig(dsp.copy(replayGainPreampDb = (dsp.replayGainPreampDb - 0.5f).coerceIn(-12f, 12f)))
                },
                onStepPlus = {
                    library.setDspConfig(dsp.copy(replayGainPreampDb = (dsp.replayGainPreampDb + 0.5f).coerceIn(-12f, 12f)))
                },
                resetLabel = if (dsp.replayGainPreampDb != 0f) "0 dB" else null,
                onReset = { library.setDspConfig(dsp.copy(replayGainPreampDb = 0f)) }
            )
            Text(
                "Raises or lowers the volume of songs with loudness data after normalization.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            DspSliderControl(
                title = "Untagged tracks preamp",
                valueText = formatDbSigned(dsp.untaggedPreampDb),
                value = dsp.untaggedPreampDb,
                range = -12f..12f,
                television = television,
                onChange = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                    library.setDspConfig(dsp.copy(untaggedPreampDb = snapped))
                },
                onStepMinus = {
                    library.setDspConfig(dsp.copy(untaggedPreampDb = (dsp.untaggedPreampDb - 0.5f).coerceIn(-12f, 12f)))
                },
                onStepPlus = {
                    library.setDspConfig(dsp.copy(untaggedPreampDb = (dsp.untaggedPreampDb + 0.5f).coerceIn(-12f, 12f)))
                },
                resetLabel = if (dsp.untaggedPreampDb != 0f) "0 dB" else null,
                onReset = { library.setDspConfig(dsp.copy(untaggedPreampDb = 0f)) }
            )
            Text(
                "Sets how loud songs without loudness data play relative to normalized songs.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            if (!television) {
                DownloadToggle("Prevent clipping", dsp.preventClipping) {
                    library.setDspConfig(dsp.copy(preventClipping = it))
                }
            } else {
                Key("Prevent clipping · " + if (dsp.preventClipping) "On" else "Off", dsp.preventClipping) {
                    library.setDspConfig(dsp.copy(preventClipping = !dsp.preventClipping))
                }
            }
            Text(
                "Reduces loud peaks that could distort, especially when you boost the volume or EQ.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )
        }

        // 5.6 Silence Skipping
        DspPanel(television) {
            Text("Silence Skipping", color = lime, style = MaterialTheme.typography.titleMedium)

            if (!television) {
                DownloadToggle("Skip silence", dsp.skipSilence) {
                    library.setDspConfig(dsp.copy(skipSilence = it))
                }
            } else {
                Key("Skip silence · " + if (dsp.skipSilence) "On" else "Off", dsp.skipSilence) {
                    library.setDspConfig(dsp.copy(skipSilence = !dsp.skipSilence))
                }
            }
            Text(
                "Drops contiguous quiet passages below the threshold with a 10 ms click-free ramp.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            if (dsp.skipSilence) {
                HorizontalDivider(color = muted.copy(alpha = 0.35f))

                DspSliderControl(
                    title = "Silence threshold",
                    valueText = "${dsp.silenceThresholdDb.roundToInt()} dB",
                    value = dsp.silenceThresholdDb,
                    range = -60f..-30f,
                    television = television,
                    onChange = { raw ->
                        library.setDspConfig(dsp.copy(silenceThresholdDb = raw.roundToInt().toFloat().coerceIn(-60f, -30f)))
                    },
                    onStepMinus = {
                        library.setDspConfig(dsp.copy(silenceThresholdDb = (dsp.silenceThresholdDb - 1f).coerceIn(-60f, -30f)))
                    },
                    onStepPlus = {
                        library.setDspConfig(dsp.copy(silenceThresholdDb = (dsp.silenceThresholdDb + 1f).coerceIn(-60f, -30f)))
                    },
                    resetLabel = if (dsp.silenceThresholdDb != -46f) "-46 dB" else null,
                    onReset = { library.setDspConfig(dsp.copy(silenceThresholdDb = -46f)) }
                )

                HorizontalDivider(color = muted.copy(alpha = 0.35f))

                DspSliderControl(
                    title = "Minimum silence duration",
                    valueText = "${dsp.silenceMinMs} ms",
                    value = dsp.silenceMinMs.toFloat(),
                    range = 150f..1000f,
                    television = television,
                    onChange = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(150, 1000)
                        library.setDspConfig(dsp.copy(silenceMinMs = snapped))
                    },
                    onStepMinus = {
                        library.setDspConfig(dsp.copy(silenceMinMs = (dsp.silenceMinMs - 50).coerceIn(150, 1000)))
                    },
                    onStepPlus = {
                        library.setDspConfig(dsp.copy(silenceMinMs = (dsp.silenceMinMs + 50).coerceIn(150, 1000)))
                    },
                    resetLabel = if (dsp.silenceMinMs != 300) "300 ms" else null,
                    onReset = { library.setDspConfig(dsp.copy(silenceMinMs = 300)) }
                )
            }
        }

        // 5.7 USB DAC Bit-Perfect / Exclusive Mode
        DspPanel(television) {
            Text("USB DAC Output", color = lime, style = MaterialTheme.typography.titleMedium)

            if (!television) {
                DownloadToggle("USB DAC bit-perfect mode", dsp.usbExclusiveMode) {
                    library.setDspConfig(dsp.copy(usbExclusiveMode = it))
                }
            } else {
                Key("USB DAC bit-perfect mode · " + if (dsp.usbExclusiveMode) "On" else "Off", dsp.usbExclusiveMode) {
                    library.setDspConfig(dsp.copy(usbExclusiveMode = !dsp.usbExclusiveMode))
                }
            }
            Text(
                "Requests direct PCM handoff to a connected USB DAC at the source rate and bit depth, bypassing software DSP. Falls back safely if unsupported.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = 0.35f))

            DspFactRow(
                label = "USB audio device",
                value = usb.deviceName ?: "Not connected",
                highlight = usb.connected
            )
            val statusText = when {
                usb.bitPerfectActive -> "Bit-perfect active"
                usb.exclusiveRequested && usb.connected -> "Standard fallback"
                usb.exclusiveRequested -> "Waiting for USB DAC"
                usb.connected -> "Standard output"
                else -> "Off"
            }
            DspFactRow(
                label = "Handoff status",
                value = statusText,
                highlight = usb.bitPerfectActive,
                warn = usb.exclusiveRequested && usb.connected && !usb.bitPerfectActive
            )
            usb.fallbackReason?.takeIf { usb.exclusiveRequested && !usb.bitPerfectActive }?.let { reason ->
                DspFactRow("Fallback reason", reason)
            }
            usb.formatSummary()?.let { summary ->
                DspFactRow("Active PCM", summary, highlight = usb.bitPerfectActive)
            }
        }

        if (dsp != AudioDspConfig()) {
            if (television) {
                Key("Reset Audio DSP defaults") { library.setDspConfig(AudioDspConfig()) }
            } else {
                SecondaryButton(
                    onClick = { library.setDspConfig(AudioDspConfig()) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reset Audio DSP defaults")
                }
            }
        }
        }
    }
}
