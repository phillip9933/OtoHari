package app.otohari.listening

import androidx.compose.runtime.Composable
import app.otohari.core.InterfaceLabel
import app.otohari.core.Kind
import app.otohari.core.Pin
import app.otohari.home.HomeModel

@Composable
internal fun PinButton(
    pin: Pin,
    model: HomeModel,
    specifyKind: Boolean = false,
    button: @Composable (String, () -> Unit) -> Unit
) {
    if (!model.canPin) return
    val pinned = pin in model.layout
    val label = when {
        specifyKind && pin.kind == Kind.Track -> if (pinned) InterfaceLabel.UnpinSongShort else InterfaceLabel.PinSongShort
        specifyKind && pin.kind == Kind.Album -> if (pinned) InterfaceLabel.UnpinAlbumShort else InterfaceLabel.PinAlbumShort
        else -> if (pinned) InterfaceLabel.UnpinShort else InterfaceLabel.PinShort
    }
    button(LocalLanguage.current.active[label]) { model.toggle(pin) }
}

internal val LocalCatalogHome = androidx.compose.runtime.staticCompositionLocalOf<HomeModel?> { null }

@Composable
internal fun CatalogPinAction(pin: Pin?, television: Boolean) {
    val home = LocalCatalogHome.current ?: return
    if (pin == null || !home.canPin) return
    val pinned = pin in home.layout
    val label = LocalLanguage.current.active[if (pinned) InterfaceLabel.UnpinHome else InterfaceLabel.PinHome]
    if (television) Key(label) { home.toggle(pin) }
    else AlbumIcon(label, R.drawable.oh_pin, active = pinned) { home.toggle(pin) }
}
