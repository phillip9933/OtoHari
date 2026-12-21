package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.HandoffAction
import app.otohari.core.HandoffDevice

@Composable
internal fun PlayerHandoffRow(link: PlayerHandoffLink, television: Boolean, open: () -> Unit) {
    if (television) {
        Key("Player handoff", click = open)
        return
    }
    Surface(onClick = open, color = panel, contentColor = lettering,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.oh_smartphone), null, tint = lime)
            Column(Modifier.weight(1f)) {
                Text("Player handoff", style = MaterialTheme.typography.titleMedium)
                Text(if (link.enabled) link.name else "Move your queue between players",
                    style = MaterialTheme.typography.bodyMedium, color = muted)
            }
            Icon(painterResource(R.drawable.oh_chevron_right), null, tint = muted)
        }
    }
}

@Composable
internal fun HandoffScreen(link: PlayerHandoffLink, television: Boolean, close: () -> Unit) {
    var editing by remember(link) { mutableStateOf(false) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!television) AccountToolbar("Player handoff", false, !link.enabled || link.busy, false, close, link::refresh)
        else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Key("Back", click = close)
            Text("Player handoff", Modifier.weight(1f), color = headingInk, style = MaterialTheme.typography.titleLarge)
            if (link.enabled) Key("Refresh", click = link::refresh)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                AccountCard {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(link.enabled, role = Role.Switch, onValueChange = link::enable),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Allow player handoff", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        ListeningSwitch(link.enabled, null)
                    }
                    Text("Other players signed in to your DN account can see the current song, control playback and move queues while this app is open.",
                        style = MaterialTheme.typography.bodyMedium, color = muted)
                    if (link.enabled) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(link.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { editing = true }) { Text("Rename") }
                    }
                }
            }
            if (!link.enabled) item {
                Text("Requires a DN server with player handoff enabled. Turn it on for both players.",
                    color = muted, style = MaterialTheme.typography.bodyMedium)
            } else {
                if (link.problem.isNotBlank()) item { Text(link.problem, color = muted) }
                if (link.actionError.isNotBlank()) item { Text(link.actionError, color = warning) }
                if (!link.unsupported) {
                    item { Heading("Other players") }
                    if (link.peers.isEmpty() && link.problem.isBlank()) item {
                        Text(if (link.here == null) "Looking for players…" else
                            "Open the other player and enable handoff with the same account.", color = muted)
                    }
                    if (link.here?.title != null && link.here?.canTransfer == false) item {
                        Text("To move this queue, choose a fully loaded queue of up to 2,000 local songs.", color = muted)
                    }
                    items(link.peers, key = { it.id }) { peer -> LinkedPlayer(link, peer, television) }
                }
            }
        }
    }
    if (editing) {
        var draft by remember { mutableStateOf(link.name) }
        val valid = link.validName(draft.trim())
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("Player name") },
            text = {
                OutlinedTextField(draft, { draft = it }, singleLine = true, isError = !valid,
                    label = { Text("Player name") }, supportingText = { if (!valid) Text("Choose a shorter name.") })
            },
            confirmButton = {
                TextButton(onClick = { link.rename(draft); editing = false }, enabled = valid) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

@Composable
private fun LinkedPlayer(link: PlayerHandoffLink, peer: HandoffDevice, television: Boolean) {
    val blocked = link.blocked || link.busy || peer.busy || link.here?.busy == true
    AccountCard {
        Text(peer.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(peer.title?.takeIf { it.isNotBlank() } ?: "Nothing playing", color = muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (link.blocked) Text("Switch to local playback to use handoff.", color = muted)
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (blocked && !link.blocked) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (!peer.title.isNullOrBlank()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                @Composable
                fun transport(label: String, icon: Int, action: HandoffAction) {
                    val send = { link.control(peer, action) }
                    if (television) {
                        SecondaryButton(send, enabled = !blocked) { Text(label) }
                    } else {
                        FilledTonalIconButton(onClick = send, enabled = !blocked,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = phoneRaised, contentColor = lettering)) {
                            Icon(painterResource(icon), "$label on ${peer.name}", Modifier.size(20.dp))
                        }
                    }
                }
                transport("Previous", R.drawable.oh_skip_back, HandoffAction.Previous)
                if (peer.playing) transport("Pause", R.drawable.oh_pause_filled, HandoffAction.Pause)
                else transport("Play", R.drawable.oh_play_filled, HandoffAction.Play)
                transport("Next", R.drawable.oh_skip_forward, HandoffAction.Next)
            }
        }
        if (peer.canTransfer || link.here?.canTransfer == true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (peer.canTransfer) SecondaryButton({ link.control(peer, HandoffAction.Transfer) },
                    Modifier.weight(1f), enabled = !blocked, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Continue here", textAlign = TextAlign.Center)
                }
                if (link.here?.canTransfer == true) SecondaryButton({ link.control(peer, HandoffAction.Transfer, send = true) },
                    Modifier.weight(1f), enabled = !blocked, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Move queue there", textAlign = TextAlign.Center)
                }
            }
        }
    }
}
