package app.otohari.listening

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer

internal enum class JamTab { Queue, People, Settings }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JamSheet(title: String, exit: String, back: () -> Unit, busy: Boolean = false,
                      refresh: (() -> Unit)? = null, confirm: String? = null, destructive: Boolean = false,
                      commit: () -> Unit = {}, secure: Boolean = false, tab: JamTab? = null, change: (JamTab) -> Unit = {},
                      content: @Composable () -> Unit) {
    if (LocalTelevision.current) {
        AlertDialog(onDismissRequest = back, title = { Text(title, maxLines = 2) }, text = content,
            confirmButton = {
                when {
                    busy -> CircularProgressIndicator()
                    confirm != null -> Key(confirm, click = commit)
                    refresh != null -> TextButton(onClick = refresh) { Text("Refresh") }
                }
            }, dismissButton = { TextButton(onClick = back, enabled = !busy) { Text(exit) } })
        return
    }
    // A dismissed child returns to its parent without dismissing the parent's sheet state.
    val blocked by rememberUpdatedState(busy)
    key(exit, confirm) {
        ModalBottomSheet(onDismissRequest = back, containerColor = panel,
            properties = ModalBottomSheetProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
                confirmValueChange = { it != SheetValue.Hidden || !blocked }),
            dragHandle = { BottomSheetDefaults.DragHandle(modifier = Modifier.padding(top = 2.dp)) }) {
            Column(Modifier.fillMaxWidth().then(if (tab != null) Modifier.fillMaxHeight(.80f) else Modifier)
                .padding(horizontal = 18.dp).padding(bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (exit == "Back") AlbumIcon(exit, R.drawable.oh_arrow_left, raised = false, click = back)
                    Text(title, Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (busy) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                    else if (refresh != null) AlbumIcon("Refresh", R.drawable.oh_refresh_cw, raised = false, click = refresh)
                    if (exit == "Close" && !busy) AlbumIcon(exit, R.drawable.oh_x, raised = false, click = back)
                }
                if (tab != null) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).selectableGroup()
                        .background(phoneRaised, MaterialTheme.shapes.large)) {
                        for (item in JamTab.entries) {
                            val selected = tab == item
                            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                                .selectable(selected, role = Role.Tab) { change(item) }
                                .padding(3.dp).then(if (selected) Modifier.background(actionFill, MaterialTheme.shapes.medium) else Modifier)
                                .heightIn(min = 42.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                                Text(item.name, color = if (selected) actionInk else lettering,
                                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().padding(top = 8.dp)) { content() }
                if (confirm != null) {
                    FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = back, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(exit) }
                        if (destructive) TextButton(onClick = commit, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(confirm, color = warning)
                        } else PrimaryButton(commit, enabled = !busy) { Text(confirm) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun JamTrack(library: LibraryPlayer, track: Track?, credit: String? = null, current: Boolean = false,
                      expanded: Boolean = false, directPlay: Boolean = false, click: (() -> Unit)? = null) {
    val title = track?.title ?: "Unavailable song"
    Row(Modifier.fillMaxWidth().then(if (click == null) Modifier else
        Modifier.clickable(onClick = click, role = Role.Button, onClickLabel = when {
            directPlay -> "Play now"
            expanded -> "Hide actions"
            else -> "Show actions"
        }))
        .semantics(mergeDescendants = true) {}.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QueueCover(library, track, if (current) 68 else 46)
        Column(Modifier.weight(1f)) {
            Text(title, style = if (current) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, color = if (current) lime else lettering, maxLines = 2, overflow = TextOverflow.Ellipsis)
            track?.let { Text(it.artist, style = MaterialTheme.typography.bodyMedium, color = muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (credit != null) Text(credit, color = muted, style = MaterialTheme.typography.labelMedium)
        }
        if (click != null) Icon(painterResource(if (directPlay) R.drawable.oh_play else if (expanded) R.drawable.oh_x else R.drawable.oh_ellipsis_vertical),
            null, Modifier.size(20.dp), tint = muted)
    }
}

@Composable
internal fun JamSection(title: String) {
    Text(title, Modifier.padding(top = 8.dp), color = lime, fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun JamPlaybackAction(label: String, icon: Int, click: () -> Unit) {
    if (LocalTelevision.current) Key(label, click = click)
    else PrimaryButton(click, Modifier.fillMaxWidth()) {
        Icon(painterResource(icon), null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
internal fun JamPolicy(label: String, description: String, enabled: Boolean, televisionAction: String, request: () -> Unit) {
    if (LocalTelevision.current) return Key(televisionAction, click = request)
    Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = { request() })
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, color = lettering, style = MaterialTheme.typography.titleMedium)
            Text(description, color = muted, style = MaterialTheme.typography.bodyMedium)
        }
        ListeningSwitch(enabled, null)
    }
}

@Composable
internal fun JamPersonLabel(name: String, role: String, photo: android.graphics.Bitmap?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(42.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
            val first = name.firstOrNull()
            if (photo != null) Image(photo.asImageBitmap(), null, Modifier.fillMaxSize().clip(CircleShape))
            else if (first?.isLetterOrDigit() == true) Text(first.uppercase(), color = lime, fontWeight = FontWeight.Bold)
            else Icon(painterResource(R.drawable.oh_user_round), null, Modifier.size(22.dp), tint = lime)
        }
        Column(Modifier.weight(1f)) {
            Text(name, color = lettering, style = MaterialTheme.typography.titleMedium)
            Text(role, color = muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun JamHostTransport(library: LibraryPlayer, held: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally)) {
        if (!held) AlbumIcon("Previous", R.drawable.oh_skip_back) { library.previous() }
        val label = if (held) "Resume Jam" else "Pause Jam"
        FilledIconButton(onClick = { library.pauseJam(!held) }, modifier = Modifier.size(56.dp)
            .semantics { text = AnnotatedString(label) }, shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = actionFill, contentColor = actionInk)) {
            Icon(painterResource(if (held) R.drawable.oh_play_filled else R.drawable.oh_pause_filled), null)
        }
        if (!held) AlbumIcon("Next", R.drawable.oh_skip_forward) { library.next() }
    }
}
