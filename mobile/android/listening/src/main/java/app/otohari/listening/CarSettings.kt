package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.CarAction
import app.otohari.core.CarLayout
import app.otohari.core.CarTab
import app.otohari.playback.PlaybackPreferences

@Composable
internal fun PhoneCarSettings(prefs: PlaybackPreferences, downloads: Boolean) {
    val layout by prefs.carLayout.collectAsState()
    val tabs = layout.normalizedTabs
    val actions = layout.normalizedActions
    val remainingTabs = CarTab.entries.filter { it !in tabs && (downloads || it != CarTab.Downloads) }
    val remainingActions = CarAction.entries.filter { it !in actions }
    val target = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)

    PhoneSettingTitle("Android Auto")
    Text(
        "Choose which top-level tabs and Now Playing buttons appear in Android Auto. Changes apply automatically.",
        color = muted,
        style = MaterialTheme.typography.bodySmall,
    )

    Heading("Browse tabs (${tabs.size} of ${CarLayout.MAX_TABS})")
    StoragePanel {
        Text(
            "Android Auto supports up to ${CarLayout.MAX_TABS} top-level tabs. Reorder or swap any section below.",
            color = muted,
            style = MaterialTheme.typography.bodySmall,
        )
        tabs.forEachIndexed { index, tab ->
            if (index > 0) HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${index + 1}. ${tab.title}", Modifier.weight(1f), color = lettering)
                if (index > 0) {
                    TextButton(
                        onClick = { prefs.setCarLayout(layout.moveTab(tab, -1)) },
                        modifier = target.semantics { contentDescription = "Move ${tab.title} up" },
                    ) { Text("Up") }
                }
                if (index < tabs.lastIndex) {
                    TextButton(
                        onClick = { prefs.setCarLayout(layout.moveTab(tab, 1)) },
                        modifier = target.semantics { contentDescription = "Move ${tab.title} down" },
                    ) { Text("Down") }
                }
                TextButton(
                    onClick = { prefs.setCarLayout(layout.toggleTab(tab)) },
                    enabled = tabs.size > 1,
                    modifier = target.semantics { contentDescription = "Remove ${tab.title} tab" },
                ) { Text("Remove") }
            }
        }
        if (remainingTabs.isNotEmpty()) {
            HorizontalDivider()
            Text(
                if (tabs.size >= CarLayout.MAX_TABS) "Remove a tab above to add another." else "Add tab",
                color = muted,
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tab in remainingTabs) {
                    SecondaryButton(
                        onClick = { prefs.setCarLayout(layout.toggleTab(tab)) },
                        enabled = tabs.size < CarLayout.MAX_TABS,
                        modifier = Modifier.semantics { contentDescription = "Add ${tab.title} tab" },
                    ) { Text(tab.title) }
                }
            }
        }
    }

    Heading("Browsing style")
    StoragePanel {
        DownloadToggle("Artwork grid for playlists and pinned items", layout.gridBrowse) {
            prefs.setCarLayout(layout.copy(gridBrowse = it))
        }
        HorizontalDivider()
        DownloadToggle("Show album and playlist artwork", layout.showArtwork) {
            prefs.setCarLayout(layout.copy(showArtwork = it))
        }
        if (downloads) {
            HorizontalDivider()
            DownloadToggle("Downloaded music only in car", layout.offlineOnly) {
                prefs.setCarLayout(layout.copy(offlineOnly = it))
            }
            Text(
                "Shows only offline downloads (and Play Queue if enabled) in Android Auto without switching your phone offline.",
                color = muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    Heading("Now Playing buttons (${actions.size} of ${CarLayout.MAX_ACTIONS})")
    StoragePanel {
        Text(
            "Custom actions appear on the Android Auto playback controls and overflow bar.",
            color = muted,
            style = MaterialTheme.typography.bodySmall,
        )
        if (actions.isEmpty()) {
            Text("No extra Now Playing buttons selected.", color = muted, style = MaterialTheme.typography.bodySmall)
        }
        actions.forEachIndexed { index, action ->
            if (index > 0) HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${index + 1}. ${action.title}", Modifier.weight(1f), color = lettering)
                if (index > 0) {
                    TextButton(
                        onClick = { prefs.setCarLayout(layout.moveAction(action, -1)) },
                        modifier = target.semantics { contentDescription = "Move ${action.title} up" },
                    ) { Text("Up") }
                }
                if (index < actions.lastIndex) {
                    TextButton(
                        onClick = { prefs.setCarLayout(layout.moveAction(action, 1)) },
                        modifier = target.semantics { contentDescription = "Move ${action.title} down" },
                    ) { Text("Down") }
                }
                TextButton(
                    onClick = { prefs.setCarLayout(layout.toggleAction(action)) },
                    modifier = target.semantics { contentDescription = "Remove ${action.title} button" },
                ) { Text("Remove") }
            }
        }
        if (remainingActions.isNotEmpty()) {
            HorizontalDivider()
            Text(
                if (actions.size >= CarLayout.MAX_ACTIONS) "Remove a button above to add another." else "Add button",
                color = muted,
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (action in remainingActions) {
                    SecondaryButton(
                        onClick = { prefs.setCarLayout(layout.toggleAction(action)) },
                        enabled = actions.size < CarLayout.MAX_ACTIONS,
                        modifier = Modifier.semantics { contentDescription = "Add ${action.title} button" },
                    ) { Text(action.title) }
                }
            }
        }
    }

    SecondaryButton(onClick = { prefs.setCarLayout(CarLayout()) }) {
        Text("Restore Android Auto defaults")
    }
}
