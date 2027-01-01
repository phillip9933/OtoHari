package app.otohari.phone

import android.text.format.Formatter
import app.otohari.listening.ListeningSwitch
import app.otohari.listening.PrimaryButton
import app.otohari.listening.SecondaryButton
import app.otohari.listening.phoneSegmentColors
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.phillip9933.appupdater.AndroidUpdateChannel
import io.github.phillip9933.appupdater.AndroidUpdateRelease
import io.github.phillip9933.appupdater.UpdateError
import io.github.phillip9933.appupdater.UpdateState
import java.text.DateFormat
import java.util.Date

@Composable
internal fun UpdateScreen(
    state: UpdateState,
    actions: UpdateActions,
    canInstall: Boolean,
    preparing: Boolean,
    failure: String?,
    close: () -> Unit,
) {
    val idle = !state.checking && !state.downloading && !preparing
    val error = failure ?: state.error?.takeUnless { it == UpdateError.CANCELLED }?.description()
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column {
                Row(
                    Modifier.padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("App updates", Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = close) { Text("Close") }
                }
                HorizontalDivider()
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    UpdateFacts(state.installedVersion, state.lastChecked)
                    InstalledNotes(state.installedVersion)
                    when {
                        state.checking -> {
                            Text("Checking GitHub for updates…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        state.available == null && state.lastChecked > 0 && error == null ->
                            Text("No newer phone update found on the ${state.channel.name.lowercase()} channel. " +
                                "Releases with missing or duplicate phone APKs are skipped.",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    SecondaryButton(onClick = actions::check, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text("Check for updates")
                    }
                    if (error != null) {
                        Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error)
                    }
                    state.available?.let { release ->
                        key(release.tag) {
                            AvailableUpdate(release, state, actions, canInstall, preparing, idle)
                        }
                    }
                    HorizontalDivider()
                    UpdatePreferences(state, actions, idle)
                }
            }
        }
    }
}

@Composable
private fun UpdateFacts(version: String, checked: Long) {
    val date = remember(checked) {
        if (checked > 0) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(checked))
        else "Never"
    }
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text("Installed version", style = MaterialTheme.typography.labelLarge)
        Text(version, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    }
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text("Last checked", style = MaterialTheme.typography.labelLarge)
        Text(date, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AvailableUpdate(
    release: AndroidUpdateRelease,
    state: UpdateState,
    actions: UpdateActions,
    canInstall: Boolean,
    preparing: Boolean,
    idle: Boolean,
) {
    val tag = release.tag
    val version = tag.removePrefix("android-v")
    val context = LocalContext.current
    val size = remember(context, release.sizeBytes) { Formatter.formatFileSize(context, release.sizeBytes) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Available update $version", Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            when {
                state.ready -> {
                    Text(if (preparing) "Preparing update…" else "Verified and ready to install.",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (canInstall) {
                        PrimaryButton(onClick = { actions.install(tag) }, enabled = idle) { Text("Install update") }
                    } else {
                        Text("Allow OtoHari to install apps in Android settings, then return here to install this update.")
                        SecondaryButton(onClick = { actions.permission(tag) }, enabled = idle) {
                            Text("Allow app installs")
                        }
                    }
                }
                state.downloading -> {
                    Text("${Formatter.formatFileSize(context, state.bytesDownloaded)} of $size")
                    LinearProgressIndicator(
                        progress = { (state.bytesDownloaded.toFloat() / release.sizeBytes.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Update download" },
                    )
                    SecondaryButton(onClick = { actions.cancel(tag) }) { Text("Cancel download") }
                }
                else -> {
                    Text("Android download · $size")
                    PrimaryButton(onClick = { actions.download(tag) }, enabled = idle) { Text("Download update") }
                }
            }
            if (state.offer && !state.downloading) {
                TextButton(onClick = { actions.dismiss(tag) }, enabled = idle) { Text("Dismiss reminder") }
            }
            var expanded by rememberSaveable { mutableStateOf(false) }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            ) { Text("Release notes for available update $version") }
            if (expanded) {
                Text(plainNotes(release.notes).ifEmpty { "No release notes were published for this version." },
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun UpdatePreferences(state: UpdateState, actions: UpdateActions, enabled: Boolean) {
    Text("GitHub updates", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Text("Release channel", style = MaterialTheme.typography.labelLarge)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        AndroidUpdateChannel.entries.forEachIndexed { index, channel ->
            SegmentedButton(
                selected = state.channel == channel,
                onClick = { if (state.channel != channel) actions.channel(channel) },
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = phoneSegmentColors(),
                shape = SegmentedButtonDefaults.itemShape(index, AndroidUpdateChannel.entries.size),
            ) { Text(if (channel == AndroidUpdateChannel.STABLE) "Stable" else "Beta") }
        }
    }
    UpdateSwitch("Check automatically", state.automaticChecks, enabled, actions::automatic)
    UpdateSwitch("Download automatically on Wi-Fi", state.wifiDownload, enabled, actions::wifi)
}

@Composable
private fun UpdateSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f))
        ListeningSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
