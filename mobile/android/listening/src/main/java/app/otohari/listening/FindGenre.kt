package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
internal fun ColumnScope.FindGenre(rows: List<Pick>, television: Boolean, select: (DiscoverGuide) -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var term by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val target = genreGuide(term)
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
        shape = RoundedCornerShape(12.dp),
        label = { Text(language[InterfaceLabel.GenreInput]) }, singleLine = true, isError = term.isNotBlank() && target == null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { target?.let(select) }))
    if (term.isNotBlank() && target == null) Text(language[InterfaceLabel.GenreInvalid], color = MaterialTheme.colorScheme.error)
    if (target != null) {
        if (television) Key(language[InterfaceLabel.GenreBrowse], true) { select(target) }
        else PrimaryButton(onClick = { select(target) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.oh_tags), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(language[InterfaceLabel.GenreBrowse], fontWeight = FontWeight.Bold)
        }
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 6.dp else 8.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        items(rows.filter { it.pin.title.contains(term.trim(), ignoreCase = true) }) { pick ->
            genreGuide(pick.pin.id)?.let { option ->
                if (television) Key(option.title) { select(option) }
                else Surface(onClick = { select(option) }, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.oh_tags), null, Modifier.size(18.dp), tint = lime)
                        Text(option.title, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                    }
                }
            }
        }
    }
    if (television) LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
}
