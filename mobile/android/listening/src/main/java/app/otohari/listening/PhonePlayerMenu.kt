package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.RoundedCornerShape
import app.otohari.core.Track

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhonePlayerMenu(track: Track, dismiss: () -> Unit, libraryActions: @Composable () -> Unit,
                             playbackActions: @Composable () -> Unit, edit: @Composable () -> Unit,
                             collapse: () -> Unit, shortcuts: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = panel, contentColor = lettering, dragHandle = {
            BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
        }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("More actions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                AlbumIcon("Close", R.drawable.oh_x, click = dismiss)
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Text(track.title, Modifier.padding(start = 10.dp, top = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (track.artist.isNotBlank()) Text(track.artist, Modifier.padding(start = 10.dp, bottom = 10.dp),
                    color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                shortcuts()
                ActionGroup("Library actions", R.drawable.oh_library_big, libraryActions)
                ActionGroup("Playback options", R.drawable.oh_sliders_horizontal, playbackActions)
                HorizontalDivider(color = muted.copy(alpha = .32f))
                Text("Now Playing", Modifier.padding(10.dp), style = MaterialTheme.typography.labelLarge, color = muted)
                edit()
                MenuAction(false, R.drawable.oh_chevron_down, "Close player", click = collapse)
            }
        }
    }
}

@Composable
private fun ActionGroup(title: String, @DrawableRes icon: Int, actions: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    HorizontalDivider(color = muted.copy(alpha = .32f))
    TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        colors = ButtonDefaults.textButtonColors(contentColor = lettering),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Icon(painterResource(icon), null, Modifier.size(19.dp))
        Text(title, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold)
        Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp).rotate(if (open) 180f else 0f))
    }
    if (open) actions()
}

/** Keep common song actions in reach and leave the source list visible around the dialog. */
@Composable
internal fun PhoneTrackMenu(track: Track, close: () -> Unit, actions: @Composable () -> Unit, extra: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().padding(20.dp).widthIn(max = 480.dp).fillMaxWidth(),
            color = panel, contentColor = lettering, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(track.title, Modifier.padding(horizontal = 10.dp, vertical = 14.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    actions()
                    ActionGroup("More actions", R.drawable.oh_ellipsis_vertical, extra)
                }
                TextButton(close, Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
}
