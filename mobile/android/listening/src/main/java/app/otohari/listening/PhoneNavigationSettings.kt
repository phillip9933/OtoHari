package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.InterfaceAppearance
import app.otohari.core.InterfaceLabel
import app.otohari.core.StartScreen
import app.otohari.playback.PlaybackPreferences

private val StartScreen.caption get() = when (this) {
    StartScreen.Automatic -> InterfaceLabel.Automatic
    StartScreen.Home -> InterfaceLabel.Home
    StartScreen.Library -> InterfaceLabel.Library
    StartScreen.Player -> InterfaceLabel.NowPlaying
    StartScreen.Discover -> InterfaceLabel.Discover
}

@Composable
internal fun PhoneNavigationSettings(prefs: PlaybackPreferences, downloads: Boolean) {
    val language = LocalLanguage.current.active
    val style by prefs.interfaceAppearance.collectAsState()
    val start by prefs.startScreen.collectAsState()
    val card = RoundedCornerShape(12.dp)
    val line = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .46f)
    PhoneSettingTitle(language[InterfaceLabel.NavigationStart])
    Text(language[InterfaceLabel.Start])
    PhoneChoice(language[InterfaceLabel.Start], StartScreen.entries, start, { language[it.caption] }, prefs::setStartScreen)
    if (start == StartScreen.Automatic) Text(language[InterfaceLabel.StartAutomaticHint], color = muted)
    if (start == StartScreen.Player) Text(language[InterfaceLabel.StartPlayerHint], color = muted)
    Spacer(Modifier.height(8.dp))
    Heading(language[InterfaceLabel.NavigationBar])
    Row(Modifier.fillMaxWidth().phonePanel(panel, card).padding(4.dp)
        .selectableGroup().height(IntrinsicSize.Min)) {
        for (floating in listOf(false, true)) {
            val active = floating == style.floating
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(card)
                .background(if (active) actionFill else Color.Transparent)
                .selectable(active, role = Role.RadioButton) { prefs.setInterface(style.copy(floating = floating)) }
                .padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                Text(language[if (floating) InterfaceLabel.Floating else InterfaceLabel.Docked],
                    color = if (active) actionInk else lettering, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    Text(language[InterfaceLabel.NavigationHint].replace("{count}", InterfaceAppearance.MAX_TABS.toString()), color = muted)
    val showRequests = serverRequestsAllowed
    fun visible(id: String) = showRequests || id != PhoneTab.Requests.key
    val pinned = style.tabs.filter(::visible)
    val ordered = pinned + InterfaceAppearance.destinations.filter(::visible).filter { it !in pinned && (downloads || it != PhoneTab.Downloads.key) }
    Column(Modifier.fillMaxWidth().phonePanel(panel, card)) {
        ordered.forEachIndexed { index, id ->
            key(id) {
                if (index > 0) HorizontalDivider(color = line)
                val tab = PhoneTab.from(id)
                val title = language[tab.label]
                val selected = id in pinned
                val enabled = selected || pinned.size < InterfaceAppearance.MAX_TABS
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .toggleable(selected, enabled = enabled, role = Role.Switch) {
                            prefs.setInterface(style.copy(tabs = if (it) pinned + id else pinned - id))
                        }.padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(tab.icon), null, Modifier.size(18.dp), tint = lettering)
                        Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), color = lettering)
                        ListeningSwitch(selected, onCheckedChange = null, enabled = enabled)
                    }
                    if (selected) for (step in listOf(-1, 1)) {
                        val action = language[if (step < 0) InterfaceLabel.MoveUp else InterfaceLabel.MoveDown]
                        IconButton(enabled = index + step in pinned.indices, onClick = {
                            val moved = pinned.toMutableList()
                            moved.add(index + step, moved.removeAt(index))
                            prefs.setInterface(style.copy(tabs = moved))
                        }) {
                            Icon(painterResource(R.drawable.oh_arrow_left), "$action · $title",
                                Modifier.size(18.dp).rotate(if (step < 0) 90f else -90f))
                        }
                    }
                }
            }
        }
    }
    Text(language[InterfaceLabel.RestoreNavigation], Modifier.phonePanel(MaterialTheme.colorScheme.surfaceContainerHigh, card)
        .clickable(role = Role.Button) {
            prefs.setInterface(style.copy(floating = false, tabs = InterfaceAppearance.defaultTabs.filter(::visible)))
            prefs.setStartScreen(StartScreen.Automatic)
        }.padding(horizontal = 16.dp, vertical = 12.dp), color = lettering, fontWeight = FontWeight.SemiBold)
}
