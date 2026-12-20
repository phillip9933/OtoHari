package app.otohari.listening

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.Destination
import app.otohari.core.InterfaceLabel
import app.otohari.core.SongLink
import app.otohari.core.ShelfDisplay
import app.otohari.home.LibraryPageDisplay

// Search follows the corresponding Library page until the listener customizes this scope.
internal class SearchDisplayPreference(
    private val prefs: SharedPreferences, private val key: String?, fallback: LibraryPageDisplay
) {
    private val saved = key?.let { ShelfDisplay.decode(runCatching { prefs.getString(it, null) }.getOrNull()) }
    var value by mutableStateOf(saved?.let {
        LibraryPageDisplay(it.grid, it.columns, it.density == ShelfDisplay.Density.Compact)
    } ?: fallback)
        private set

    fun save(next: LibraryPageDisplay) {
        value = next
        if (key == null) return
        val density = if (next.compact) ShelfDisplay.Density.Compact else ShelfDisplay.Density.Normal
        prefs.edit().putString(key, ShelfDisplay(next.grid, next.columns, density = density).encode()).apply()
    }
}

@Composable
internal fun rememberSearchDisplay(owner: String?, category: Destination, page: LibraryPageDisplay): SearchDisplayPreference {
    val context = LocalContext.current.applicationContext
    val largeText = LocalDensity.current.fontScale >= 1.5f
    return remember(context, owner, category, page, largeText) {
        // Only adapt the inherited default. A saved Search view always wins.
        val fallback = when {
            category == Destination.All -> LibraryPageDisplay(false, 2)
            largeText -> page.copy(grid = false, compact = false)
            else -> page
        }
        SearchDisplayPreference(context.getSharedPreferences("home", Context.MODE_PRIVATE),
            owner?.let { it + ".search.display." + category.name }, fallback)
    }
}

private val phoneSearchScopes = listOf(
    Destination.All to InterfaceLabel.TopResults, Destination.Artists to InterfaceLabel.NavArtists,
    Destination.Albums to InterfaceLabel.NavAlbums, Destination.Tracks to InterfaceLabel.SearchSongs,
    Destination.Genres to InterfaceLabel.NavGenres, Destination.Playlists to InterfaceLabel.NavPlaylists
)

/** The library owns the query and the separate, explicit catalog lookup. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneSearchHeader(
    input: String, onInput: (String) -> Unit,
    libraryOnly: Boolean, onLibraryOnly: (Boolean) -> Unit,
    submit: () -> Unit, clear: () -> Unit, choose: (Destination) -> Unit,
    downloads: (() -> Unit)?, year: () -> Unit, smart: () -> Unit, mixes: () -> Unit,
    category: Destination = Destination.All,
    resultOptions: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit
) {
    val language = LocalLanguage.current.active
    val colors = MaterialTheme.colorScheme
    val corners = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp)
    val link = SongLink.present(input)
    val placeholder = language[InterfaceLabel.SearchMusic]
    val scale = LocalDensity.current.fontScale
    var options by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep room for suggestions when the IME reduces the available height.
        val compact = maxHeight < 340.dp
        val stacked = maxWidth < (300 * scale).dp
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
            val title: @Composable () -> Unit = {
                Text(language[InterfaceLabel.Search], Modifier.semantics { heading() }, color = lime,
                    fontWeight = FontWeight.Bold, fontSize = if (compact || stacked) 22.sp else 32.sp,
                    letterSpacing = (-0.8).sp)
            }
            val scope: @Composable () -> Unit = {
                Row(Modifier.heightIn(min = 48.dp).toggleable(libraryOnly, role = Role.Switch, onValueChange = onLibraryOnly),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(language[InterfaceLabel.LibraryOnly], color = lettering, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f, fill = stacked))
                    ListeningSwitch(libraryOnly, null)
                }
            }
            if (stacked) Column { title(); scope() }
            else FlowRow(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(end = 8.dp)) { title() }
                Box(Modifier.width(IntrinsicSize.Max)) { scope() }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, onInput, Modifier.weight(1f).ownHorizontalDrag().semantics { contentDescription = placeholder },
                    singleLine = true, shape = corners, placeholder = { Text(placeholder) },
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = panel, unfocusedContainerColor = panel,
                        unfocusedBorderColor = colors.outlineVariant, focusedBorderColor = lime,
                        focusedTextColor = lettering, unfocusedTextColor = lettering),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    trailingIcon = if (input.isEmpty()) null else ({
                        IconButton(onClick = clear) {
                            Icon(painterResource(R.drawable.oh_x), language[InterfaceLabel.ClearSearch], Modifier.size(19.dp), tint = muted)
                        }
                    }))
                Box {
                    PhoneIcon(language[InterfaceLabel.SearchOptions], R.drawable.oh_sliders_horizontal) { options = true }
                    ListeningMenu(expanded = options, onDismissRequest = { options = false }) {
                        if (!link) resultOptions { options = false }
                        DropdownMenuItem(text = { Text("Favorites") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_heart), null)
                        }, onClick = { options = false; choose(Destination.Favorites) })
                        if (downloads != null) {
                            DropdownMenuItem(text = { Text(language[InterfaceLabel.Downloads]) }, leadingIcon = {
                                Icon(painterResource(R.drawable.oh_download), null)
                            }, onClick = { options = false; choose(Destination.Downloads) })
                            DropdownMenuItem(text = { Text(language[InterfaceLabel.SearchDownloads]) }, leadingIcon = {
                                Icon(painterResource(R.drawable.oh_search), null)
                            }, onClick = { options = false; downloads() })
                        }
                        DropdownMenuItem(text = { Text("Your Year") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_calendar_plus), null)
                        }, onClick = { options = false; year() })
                        DropdownMenuItem(text = { Text("Smart playlists") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_list_music), null)
                        }, onClick = { options = false; smart() })
                        DropdownMenuItem(text = { Text("Mix Builder") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_audio_lines), null)
                        }, onClick = { options = false; mixes() })
                    }
                }
            }
            if (link) {
                if (libraryOnly) Text(language[InterfaceLabel.SearchLinkDisabled], color = muted)
                else TextButton(onClick = submit) { Text(language[InterfaceLabel.SearchLink]) }
            } else {
                val labels = phoneSearchScopes.map { language[it.second] }
                val active = phoneSearchScopes.indexOfFirst { it.first == category }.coerceAtLeast(0)
                EditorChoice(language[InterfaceLabel.SearchCategory], labels[active], labels, Modifier.fillMaxWidth()) { index ->
                    if (index != active) choose(phoneSearchScopes[index].first)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneSearchFailure(retry: () -> Unit, downloads: (() -> Unit)?) {
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(language[InterfaceLabel.SearchFailed], color = lettering)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SecondaryButton(onClick = retry) {
                Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(language[InterfaceLabel.Retry])
            }
            if (downloads != null) TextButton(onClick = downloads) { Text(language[InterfaceLabel.SearchDownloads]) }
        }
    }
}
