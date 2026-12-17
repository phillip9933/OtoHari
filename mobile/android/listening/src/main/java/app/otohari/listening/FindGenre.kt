package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@Composable
internal fun ColumnScope.FindGenre(rows: List<Pick>, television: Boolean, select: (DiscoverGuide) -> Unit, close: () -> Unit) {
    var term by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val target = genreGuide(term)
    BackHandler(onBack = close)
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Key("Cancel", click = close)
        Spacer(Modifier.width(12.dp))
        Heading("Find a genre")
    }
    OutlinedTextField(term, { term = it }, Modifier.fillMaxWidth().focusRequester(focus),
        label = { Text("Genre name") }, singleLine = true, isError = term.isNotBlank() && target == null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { target?.let(select) }))
    if (term.isNotBlank() && target == null) Text("Enter a shorter, valid genre name.")
    if (target != null) Key("Browse genre", true) { select(target) }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(rows.filter { it.pin.title.contains(term.trim(), ignoreCase = true) }) { pick ->
            genreGuide(pick.pin.id)?.let { option -> Key(option.title) { select(option) } }
        }
    }
    if (television) LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
}
