package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneWeeklyCard(
    account: DroppedNeedle.Session, album: WeeklyAlbum, busy: Boolean, receipt: String?, explanation: PickReason?,
    modifier: Modifier, choices: List<PickAction>, play: () -> Unit, view: () -> Unit, preview: (() -> Unit)?,
    save: (() -> Unit)?, queue: (() -> Unit)?, details: (() -> Unit)?, artist: (() -> Unit)?,
    why: (() -> Unit)?, tune: (() -> Unit)?, answer: (PickAction) -> Unit
) {
    val language = LocalLanguage.current.active
    val context = listOf(album.title, album.artist).filter(String::isNotBlank).joinToString(" · ")
    var menu by remember(album) { mutableStateOf(false) }
    val open = if (album.canOpen) view else details
    val reason = explanation?.text ?: album.reason
    val status = receipt ?: album.status(language)
    val hasMenu = open != null || artist != null || why != null || choices.isNotEmpty()
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = panel) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val heading = if (open == null) Modifier else Modifier.clickable(
                enabled = !busy, role = Role.Button,
                onClickLabel = language[if (album.canOpen) InterfaceLabel.ViewAlbum else InterfaceLabel.Details],
                onClick = open)
            Row(Modifier.fillMaxWidth().then(heading), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val size = Modifier.size(88.dp).clip(RoundedCornerShape(10.dp)).background(phoneRaised)
                when {
                    album.local != null -> Cover(account, requireNotNull(album.local).id, size)
                    album.group != null -> Cover(account, "", size, tile = "group:" + album.group)
                    else -> Box(size, contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(30.dp), tint = muted)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(album.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = listOf(album.artist, status).filter(String::isNotBlank).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = lime, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (explanation == null && reason.isNotBlank()) Text(reason, color = muted,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (open != null) Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
            }
            if (explanation != null && reason.isNotBlank()) Text(reason, color = muted, style = MaterialTheme.typography.bodyMedium)
            val listen = if (album.playable) play else preview
            if (listen != null || save != null || hasMenu) Row(Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (listen != null) {
                        val label = language[if (album.playable) InterfaceLabel.PlayAlbum else InterfaceLabel.PreviewMusic]
                        val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                        val width = measurer.measure(label, style, maxLines = 1).size.width
                        val showLabel = width <= constraints.maxWidth - with(androidx.compose.ui.platform.LocalDensity.current) {
                            (32.dp + 18.dp + 8.dp).roundToPx()
                        }
                        PrimaryButton(onClick = listen, enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label $context" },
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                            Icon(painterResource(if (album.playable) R.drawable.oh_play_filled else R.drawable.oh_headphones),
                                null, Modifier.size(18.dp))
                            if (showLabel) {
                                Spacer(Modifier.width(8.dp))
                                Text(label, style = style)
                            }
                        }
                    }
                }
                if (save != null) {
                    val label = language[if (album.saved) InterfaceLabel.RemoveLater else InterfaceLabel.SaveLater]
                    IconButton(onClick = save, enabled = !busy, modifier = Modifier.size(48.dp).semantics { selected = album.saved }) {
                        Box(Modifier.size(44.dp).background(if (album.saved) actionFill else phoneRaised, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(if (album.saved) R.drawable.oh_check else R.drawable.oh_bookmark),
                                "$label · $context", Modifier.size(21.dp), tint = if (album.saved) actionInk else lettering)
                        }
                    }
                }
                if (hasMenu) PhoneIcon(language[InterfaceLabel.More] + " · " + context, R.drawable.oh_ellipsis_vertical) {
                    if (!busy) menu = true
                }
            }
        }
    }
    if (menu) ModalBottomSheet(onDismissRequest = { menu = false }, containerColor = panel, contentColor = lettering,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        fun choose(action: () -> Unit) {
            menu = false
            if (!busy) action()
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(album.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (album.artist.isNotBlank()) Text(album.artist, color = muted, style = MaterialTheme.typography.bodyMedium)
                }
                AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false) { menu = false }
            }
            if (album.playable && preview != null)
                MenuAction(false, R.drawable.oh_headphones, language[InterfaceLabel.PreviewMusic]) { choose(preview) }
            if (album.canOpen) MenuAction(false, R.drawable.oh_library_big, language[InterfaceLabel.ViewAlbum]) { choose(view) }
            if (details != null) MenuAction(false, R.drawable.oh_disc_3,
                language[if (album.playable) InterfaceLabel.Editions else InterfaceLabel.Details]) { choose(details) }
            if (artist != null) MenuAction(false, R.drawable.oh_user_round, language[InterfaceLabel.MiniArtist]) { choose(artist) }
            if (queue != null) MenuAction(false, R.drawable.oh_list_plus, language[InterfaceLabel.QueueAlbum]) { choose(queue) }
            if (why != null) MenuAction(false, R.drawable.oh_info,
                language[if (explanation == null) InterfaceLabel.WhyAlbum else InterfaceLabel.LessPick]) { choose(why) }
            if (tune != null) MenuAction(false, R.drawable.oh_sliders_horizontal, language[InterfaceLabel.TuneArtists]) { choose(tune) }
            if (choices.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(language[InterfaceLabel.AnswersScope], Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = muted)
                for (choice in choices) {
                    val icon = when (choice) {
                        PickAction.Request -> R.drawable.oh_plus
                        PickAction.Known -> R.drawable.oh_check
                        PickAction.NotNow -> R.drawable.oh_clock_arrow_left
                        PickAction.Artist -> R.drawable.oh_minus
                        PickAction.Pass -> R.drawable.oh_skip_forward
                    }
                    MenuAction(false, icon, language[choice.title]) { choose { answer(choice) } }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
