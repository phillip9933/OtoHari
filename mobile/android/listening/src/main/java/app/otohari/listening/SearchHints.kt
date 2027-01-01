package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.SearchHints(account: DroppedNeedle.Session, model: HomeModel, source: BrowseSource,
                                     input: String, online: Boolean, clear: () -> Unit, choose: (SearchHint) -> Unit) {
    val language = LocalLanguage.current.active
    val recent = model.searches.matching(input, source.destination, source.artistScope)
    val draft = SearchHint.create(input, source.destination, source.artistScope)
    var suggestions by remember(account, input, source, online) { mutableStateOf(emptyList<SearchHint>()) }
    LaunchedEffect(account, input, source, online) {
        if (!online || draft == null) return@LaunchedEffect
        delay(250)
        try {
            val hits = account.libraryHints(draft)
            ensureActive()
            suggestions = hits
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { /* The submitted search owns errors and sign-in recovery. */ }
    }
    val matches = suggestions.filterNot { hit -> recent.any { hit.key == it.key } }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 10.dp, bottom = 10.dp + LocalDockInset.current)) {
        if (recent.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(language[InterfaceLabel.SavedRecentSearches]) }
                    Key(language[InterfaceLabel.SavedClearHistory], click = clear)
                }
            }
            items(recent, key = { it.key }) { hint ->
                Row { MusicRow(hint.term, hint.label, false) { choose(hint) } }
            }
        }
        if (matches.isNotEmpty()) {
            item { Heading(language[InterfaceLabel.ExploreLibrary]) }
            items(matches, key = { it.key }) { hint ->
                Row { MusicRow(hint.term, hint.label, false) { choose(hint) } }
            }
        }
        if (recent.isEmpty() && matches.isEmpty()) item { Text(language[InterfaceLabel.SearchSubmitHint], color = muted) }
    }
}
