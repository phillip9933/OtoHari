package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import app.otohari.home.LibraryPageDisplay
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel

/** Only for validated local library hits. Catalog hits can be unowned. */
@Composable
internal fun PhoneLibraryHit(account: DroppedNeedle.Session, home: HomeModel, pin: Pin,
                             display: LibraryPageDisplay, hold: (() -> Unit)?, open: () -> Unit) {
    val artist = pin.kind == Kind.Artist
    val compact = display.compact
    if (display.grid) {
        Column(Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onClick = open,
            onLongClickLabel = "Select music", onLongClick = hold).padding(bottom = if (compact) 4.dp else 12.dp)) {
            Box {
                Cover(account, pin.id, Modifier.fillMaxWidth().aspectRatio(1f), artist = pin.takeIf { artist }, group = pin.seed?.album)
                PinButton(pin, home) { _, click ->
                    Box(Modifier.align(Alignment.TopEnd)) {
                        AlbumIcon(LocalLanguage.current.active[if (pin in home.layout) InterfaceLabel.UnpinNamed else InterfaceLabel.PinNamed].replace("{title}", pin.title), R.drawable.oh_pin, active = pin in home.layout, click = click)
                    }
                }
            }
            Row(Modifier.padding(top = if (compact) 0.dp else 5.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(painterResource(R.drawable.oh_library_big), "In library", Modifier.size(14.dp), tint = lime)
                Text(pin.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = lettering)
            }
            if (pin.detail.isNotBlank()) Text(pin.detail, fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).combinedClickable(role = Role.Button, onClick = open,
            onLongClickLabel = "Select music", onLongClick = hold).padding(vertical = if (compact) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box {
                Cover(account, pin.id, Modifier.size(if (compact) 40.dp else 48.dp), artist = pin.takeIf { artist }, group = pin.seed?.album)
                if (!artist) Icon(painterResource(R.drawable.oh_library_big), "In library",
                    Modifier.align(Alignment.TopEnd).padding(3.dp).background(panel, CircleShape).padding(4.dp).size(14.dp), tint = lime)
            }
            if (artist) Icon(painterResource(R.drawable.oh_library_big), "In library", Modifier.size(14.dp), tint = lime)
            Column {
                Text(pin.title, fontSize = 16.sp, color = lettering, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                if (pin.detail.isNotBlank()) Text(pin.detail, fontSize = 14.sp, color = muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        PinButton(pin, home) { _, click ->
            IconButton(onClick = click) {
                Icon(painterResource(R.drawable.oh_pin), LocalLanguage.current.active[if (pin in home.layout) InterfaceLabel.UnpinNamed else InterfaceLabel.PinNamed].replace("{title}", pin.title), Modifier.size(18.dp),
                    tint = if (pin in home.layout) lime else muted)
            }
        }
    }
}
