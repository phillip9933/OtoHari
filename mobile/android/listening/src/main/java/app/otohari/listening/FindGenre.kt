package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@Composable
internal fun GenreSection(title: String, rows: List<Pick>, showShortcuts: Boolean, find: () -> Unit,
                         select: (DiscoverGuide) -> Unit) {
    val language = LocalLanguage.current.active
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, color = lime,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            TextButton(onClick = find) {
                Icon(painterResource(R.drawable.oh_search), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(language[InterfaceLabel.DiscoverFindGenre])
            }
        }
        if (showShortcuts) {
            val choices = remember(rows) { GenreDirectory.preview(rows) }
            ShortcutGrid(television = false) {
                for (name in choices) LibraryShortcut(false, name, R.drawable.oh_tags) {
                    genreGuide(name)?.let(select)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.FindGenre(rows: List<Pick>, television: Boolean, select: (DiscoverGuide) -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var term by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val directory = remember(rows, television) { if (television) null else GenreDirectory(rows) }
    val result = remember(directory, term) { directory?.search(term) }
    val matches = result?.names.orEmpty()
    val target = genreGuide(result?.exact ?: term)
    BackHandler(onBack = close)
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key(language[InterfaceLabel.Cancel], click = close)
            Spacer(Modifier.width(12.dp))
            Heading(language[InterfaceLabel.DiscoverFindGenre])
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Cancel], R.drawable.oh_arrow_left, raised = false, click = close)
            Text(language[InterfaceLabel.DiscoverFindGenre], Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    OutlinedTextField(term, { term = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp).focusRequester(focus),
        shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp),
        leadingIcon = if (television) null else ({ Icon(painterResource(R.drawable.oh_search), null, tint = muted) }),
        trailingIcon = if (television || term.isEmpty()) null else ({
            AlbumIcon(language[InterfaceLabel.ClearSearch], R.drawable.oh_x, raised = false) { term = "" }
        }),
        label = { Text(language[InterfaceLabel.GenreInput]) }, singleLine = true, isError = term.isNotBlank() && target == null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { target?.let(select) }))
    if (term.isNotBlank() && target == null) Text(language[InterfaceLabel.GenreInvalid], color = MaterialTheme.colorScheme.error)
    if (television) {
        if (target != null) Key(language[InterfaceLabel.GenreBrowse], true) { select(target) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp)) {
            items(rows.filter { it.pin.title.contains(term.trim(), ignoreCase = true) }) { pick ->
                genreGuide(pick.pin.id)?.let { option -> Key(option.title) { select(option) } }
            }
        }
        LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
        return
    }
    if (target != null && matches.isEmpty()) {
        PrimaryButton(onClick = { select(target) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.oh_tags), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(language[InterfaceLabel.GenreBrowse], fontWeight = FontWeight.Bold)
        }
    }
    key(term) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp + LocalDockInset.current)) {
            items(matches, key = { it }) { name ->
                DirectoryLink(name, R.drawable.oh_tags) { genreGuide(name)?.let(select) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .38f))
            }
            if (target != null && result?.exact == null && matches.isNotEmpty()) item {
                DirectoryLink(language[InterfaceLabel.GenreSearchAction].replace("{term}", target.title), R.drawable.oh_search) {
                    select(target)
                }
            }
        }
    }
}
