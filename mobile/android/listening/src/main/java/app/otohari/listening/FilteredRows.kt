package app.otohari.listening

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
internal fun FilteredSectionHeading(section: FilteredSection, television: Boolean, open: () -> Unit) {
    if (television) Key(section.name + "  ›", click = open)
    else PhoneSection(section.name, click = open)
}

/** Keep section loads independent. A slow playback lookup cannot replace a newer queue. */
internal class FilteredRows(
    private val account: DroppedNeedle.Session, private val model: HomeModel, private val player: LibraryPlayer,
    private val home: Boolean, private val tv: Boolean, private val scope: CoroutineScope,
    private val expired: () -> Unit
) {
    private val limit = Semaphore(3)
    private val pages = mutableStateMapOf<String, FilterSample>()
    private val failures = mutableStateListOf<String>()
    private val reads = mutableMapOf<String, Job>()
    private var pending by mutableStateOf<String?>(null)
    private var task: Job? = null
    private var playbackError by mutableStateOf<String?>(null)

    fun cancel() {
        task?.cancel()
        reads.values.toList().forEach { it.cancel() }
    }

    suspend fun load(section: FilteredSection) {
        // A full refresh supersedes any individual Retry already in flight.
        val job = currentCoroutineContext().job
        reads.put(section.key, job)?.cancel()
        failures.remove(section.key)
        try {
            val result = limit.withPermit { account.filterSample(section, home, tv) } ?: return
            currentCoroutineContext().ensureActive()
            pages[section.key] = result
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { if (job.isActive) expired() }
          catch (_: Exception) { if (job.isActive) failures.add(section.key) }
          finally { if (reads[section.key] === job) reads.remove(section.key) }
    }

    private fun play(section: FilteredSection, sample: FilterSample, index: Int) {
        task?.cancel()
        playbackError = null
        val request = player.requestPlay()
        pending = section.key
        task = scope.launch {
            try {
                val result = sample.playback(account, index)
                ensureActive()
                if (player.acceptPlay(request)) player.play(result.songs, result.index, result.next)
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { playbackError = section.key }
            finally { if (isActive) pending = null }
        }
    }

    fun show(list: LazyListScope, sections: List<FilteredSection>?, anchor: String?, focus: String?,
             restored: () -> Unit, browse: (FilteredSection) -> Unit,
             songMenu: @Composable (Track) -> Unit, open: (String, Pin, List<Pin>, Int) -> Unit) {
        for (section in sections.orEmpty()) {
            val id = section.key
            val display = section.slot(home)?.style(section.kind, tv) ?: continue
            val sample = pages[id]
            list.item(key = id) {
                val heading = remember { FocusRequester() }
                Box(Modifier.focusRequester(heading)) {
                    FilteredSectionHeading(section, tv) { browse(section) }
                }
                if (anchor == id && focus == id) LaunchedEffect(id) {
                    if (tv) {
                        withFrameNanos { }
                        heading.requestFocus()
                    }
                    restored()
                }
                when {
                    !display.preview -> Unit
                    id in failures -> Key("Retry " + section.name) { scope.launch { load(section) } }
                    sample == null -> Text("Loading…", color = muted)
                    sample.picks.isEmpty() -> Text("No matches.", color = muted)
                    pending == id -> Text("Preparing playback…", color = muted)
                    playbackError == id -> Text("Couldn’t start playback. Open the section to refresh.", color = muted)
                }
            }
            if (display.preview && sample != null) list.shelfPreview(account, model, display, tv, sample.picks,
                shelf = id, restoreKey = focus.takeIf { anchor == id }, restored = restored, songMenu = songMenu) { index ->
                val pin = sample.picks[index].pin
                if (pin.kind == Kind.Track) play(section, sample, index)
                else open(id, pin, sample.picks.map { it.pin }, display.width)
            }
        }
    }
}

@Composable
internal fun rememberFilteredRows(account: DroppedNeedle.Session, model: HomeModel, player: LibraryPlayer, home: Boolean,
                                  tv: Boolean, active: Boolean, revision: Int, expired: () -> Unit): FilteredRows {
    val scope = rememberCoroutineScope()
    val rows = remember(account, player, model.filters, home, tv, active) {
        FilteredRows(account, model, player, home, tv, scope, expired)
    }
    DisposableEffect(rows) { onDispose { rows.cancel() } }
    val recorded by player.historyRevision.collectAsState()
    val visible = model.filters.filter { active && it.slot(home) != null }
    LaunchedEffect(rows, revision) {
        for (section in visible) if (!section.rules.usesPlayHistory) launch { rows.load(section) }
    }
    LaunchedEffect(rows, revision, recorded) {
        for (section in visible) if (section.rules.usesPlayHistory) launch { rows.load(section) }
    }
    return rows
}
