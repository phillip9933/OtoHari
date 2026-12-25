package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.composed
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*

internal class YearActions(val settings: () -> Unit, val selectYear: (Int) -> Unit)

@Composable
internal fun ColumnScope.YearReview(
    account: DroppedNeedle.Session, player: LibraryPlayer, home: HomeModel, initial: Int, television: Boolean, foreground: Boolean,
    expired: () -> Unit, open: (Pin) -> Unit, close: () -> Unit, phone: YearActions? = null
) {
    var years by remember { mutableStateOf(emptyList<YearSummary>()) }
    var year by remember { mutableIntStateOf(initial) }
    var other by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember(year, other, retry) { mutableStateOf<String?>(null) }
    var review by remember(year, retry) { mutableStateOf<ListeningYear?>(null) }
    var comparison by remember(other, retry) { mutableStateOf<ListeningYear?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun back() {
        if (busy) return
        when {
            other != 0 -> other = 0
            choosing -> choosing = false
            year != 0 -> { year = 0; phone?.selectYear(0) }
            else -> close()
        }
    }
    BackHandler { back() }
    LaunchedEffect(year, other, retry) {
        try {
            if (years.isEmpty()) {
                val list = account.listeningYears()
                ensureActive()
                if (list.isNullOrEmpty()) {
                    failure = if (list == null) "Your Year needs DroppedNeedle 3.3 or newer." else "No listening years yet."
                    return@LaunchedEffect
                }
                years = list
            }
            if (year != 0 && review == null) {
                val result = account.listeningYear(year)
                ensureActive()
                review = result
            }
            if (other != 0) {
                val second = account.listeningYear(other)
                ensureActive()
                comparison = second
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { failure = "Couldn’t load Your Year." }
    }
    val compare = year != 0 && years.size > 1 && !choosing && other == 0 && review != null
    if (phone != null) {
        val language = LocalLanguage.current.active
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(::back, enabled = !busy) {
                Icon(painterResource(R.drawable.oh_arrow_left), language[InterfaceLabel.Back], tint = lettering)
            }
            Text(if (year == 0) "Your Year" else year.toString(), Modifier.weight(1f).semantics { heading() },
                color = lime, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            PhoneIcon(language[InterfaceLabel.Settings], R.drawable.oh_menu, phone.settings)
        }
        Spacer(Modifier.height(12.dp))
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EntryKey(if (year == 0) "Close" else "Back", television) { back() }
        Heading(if (year == 0) "Your Year" else year.toString())
        Spacer(Modifier.weight(1f))
        if (compare)
            Key("Compare years") { if (!busy) choosing = true }
    }
    val first = review
    val second = comparison
    when {
        failure != null -> {
            if (television) {
                Text(failure.orEmpty())
                Key("Retry") { retry++ }
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = LocalDockInset.current).padding(top = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(painterResource(R.drawable.oh_calendar_days), null, Modifier.size(40.dp), tint = lime)
                Text(failure.orEmpty(), color = lettering, style = MaterialTheme.typography.titleMedium)
                SecondaryButton({ retry++ }) { Text("Retry") }
            }
        }
        years.isEmpty() -> CircularProgressIndicator()
        year == 0 || choosing -> {
            if (choosing) Text("Compare $year with", color = lime, style = MaterialTheme.typography.titleMedium)
            else if (!television) Text("Revisit your most played songs, artists and albums.", color = muted, style = MaterialTheme.typography.bodyMedium)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
                items(years.filter { it.year != year }, key = { it.year }) { option ->
                    val select = {
                        if (choosing) { other = option.year; choosing = false }
                        else { year = option.year; phone?.selectYear(year) }
                        Unit
                    }
                    if (television) Row {
                        MusicRow(option.year.toString(), "${option.plays} plays · ${option.label}", false, click = select)
                    } else ReviewYearRow(option, !choosing && option.year == years.first().year, select)
                }
            }
        }
        first == null || other != 0 && second == null -> CircularProgressIndicator()
        second != null -> YearComparison(first, second, television)
        else -> YearStory(account, player, home, first, television, foreground, expired, open, busy,
            if (!television && compare) ({ choosing = true }) else null) { busy = it }
    }
}

@Composable
private fun ColumnScope.YearComparison(a: ListeningYear, b: ListeningYear, television: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = LocalDockInset.current), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("${a.summary.year} · ${b.summary.year} · Difference")
        Text("${a.summary.label} · ${b.summary.label}", color = muted)
        for (metric in a.compare(b)) MetricRow(metric, television)
        if (a.months.isNotEmpty() && b.months.isNotEmpty()) {
            Key(if (expanded) "Hide months" else "Plays by month") { expanded = !expanded }
            if (expanded) for ((left, right) in a.months.zip(b.months)) {
                val label = left.name + if (left.partial || right.partial) " · partial" else ""
                MetricRow(YearMetric(label, left.plays, right.plays), television)
            }
        }
    }
}

@Composable
private fun MetricRow(metric: YearMetric, television: Boolean) {
    Column(Modifier.fillMaxWidth().recapFocus(television)) {
        Text(metric.label, color = muted)
        Row {
            listOf(metric.first, metric.second, metric.difference).forEachIndexed { i, n ->
                Text((if (i == 2 && n != null && n > 0) "+" else "") + (n?.toString() ?: "—"),
                    Modifier.weight(1f), color = if (i == 2) lime else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

private enum class Slide(val title: String) {
    Summary("In rotation"), Songs("Top songs"), Artists("Top artists"), Albums("Top albums"),
    Genres("Genres"), New("Discoveries"), Months("Plays by month"), Encore("Encore")
}

@Composable
private fun ColumnScope.YearStory(
    account: DroppedNeedle.Session, player: LibraryPlayer, home: HomeModel, original: ListeningYear,
    television: Boolean, foreground: Boolean, expired: () -> Unit, open: (Pin) -> Unit, saving: Boolean,
    compare: (() -> Unit)?, setSaving: (Boolean) -> Unit
) {
    var checking by remember(original) { mutableStateOf(original.estimatedGenres) }
    var review by remember(original) { mutableStateOf(original) }
    val slides = remember(original) {
        buildList {
            add(Slide.Summary)
            if (original.summary.available) {
                if (original.topSongs.isNotEmpty()) add(Slide.Songs)
                if (original.topArtists.isNotEmpty()) add(Slide.Artists)
                if (original.albums.isNotEmpty()) add(Slide.Albums)
                if (original.genres.isNotEmpty() || original.estimatedGenres && original.tracks.isNotEmpty()) add(Slide.Genres)
                if (original.newCount != null || original.discoveries.isNotEmpty()) add(Slide.New)
                if (original.months.isNotEmpty()) add(Slide.Months)
                add(Slide.Encore)
            }
        }
    }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { slides.size })
    var index by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf("") }
    val activeIndex = (if (television) index else pagerState.currentPage).coerceIn(slides.indices)
    val slide = slides[activeIndex]
    fun move(step: Int) {
        if (saving) return
        auto = false
        val target = (activeIndex + step).coerceIn(slides.indices)
        if (television) index = target
        else scope.launch { pagerState.animateScrollToPage(target) }
    }
    if (!television) {
        val dragged by pagerState.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragged) { if (dragged) auto = false }
    }
    LaunchedEffect(auto, activeIndex, foreground) {
        if (activeIndex == slides.lastIndex) auto = false
        else if (auto && foreground) {
            delay(8000)
            val next = (activeIndex + 1).coerceIn(slides.indices)
            if (television) index = next
            else pagerState.animateScrollToPage(next)
        }
    }
    LaunchedEffect(original) {
        try { review = account.yearEstimates(original) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        finally { checking = false }
    }
    // Keep the slide reachable above the mini-player and tabs in short windows.
    val compact = !television && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    @Composable
    fun phoneControls(controlsSlide: Slide, controlsIndex: Int) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(controlsSlide.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                color = lettering, fontWeight = FontWeight.Bold)
            if (compare != null) TextButton(compare, enabled = !saving) { Text("Compare years", color = lime) }
        }
        if (slides.size > 1) {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                slides.indices.forEach { part ->
                    Box(Modifier.height(4.dp).weight(1f).background(
                        if (part <= controlsIndex) lime else muted.copy(alpha = .22f), RoundedCornerShape(4.dp)))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${controlsIndex + 1} of ${slides.size}", Modifier.weight(1f), color = muted, style = MaterialTheme.typography.labelLarge)
                IconButton({ move(-1) }, enabled = controlsIndex > 0 && !saving) {
                    Icon(painterResource(R.drawable.oh_chevron_left), "Previous")
                }
                if (controlsIndex < slides.lastIndex) {
                    IconButton({ auto = !auto }, enabled = !saving) {
                        Icon(painterResource(if (auto) R.drawable.oh_pause else R.drawable.oh_play),
                            if (auto) "Pause slides" else "Auto", tint = lime)
                    }
                } else IconButton({ move(-controlsIndex) }, enabled = !saving) {
                    Icon(painterResource(R.drawable.oh_refresh_cw), "Restart", tint = lime)
                }
                IconButton({ move(1) }, enabled = controlsIndex < slides.lastIndex && !saving) {
                    Icon(painterResource(R.drawable.oh_chevron_right), "Next")
                }
            }
        }
    }
    if (!television && !compact) phoneControls(slide, activeIndex)
    if (television && slides.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (activeIndex > 0) Key("Previous") { move(-1) }
        Text("${activeIndex + 1}/${slides.size}", color = muted)
        if (activeIndex < slides.lastIndex) {
            Key("Next") { move(1) }
            Key(if (auto) "Pause slides" else "Auto", auto) { auto = !auto }
        } else Key("Restart") { move(-activeIndex) }
    }
    @Composable
    fun ColumnScope.slideBody(pageSlide: Slide, pageIndex: Int) {
        if (television) Heading(pageSlide.title)
        else if (compact) Column { phoneControls(pageSlide, pageIndex) }
        if (pageSlide == Slide.Summary || pageSlide == Slide.Encore) {
            val first = review.tracks.firstOrNull()
            if (first != null && !television) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(panel)
                    .clickable { player.play(review.tracks, 0) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(account, first.albumId, Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Play your recap", color = lime, fontWeight = FontWeight.Bold)
                        Text(first.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(first.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(26.dp), tint = lime)
                }
            } else if (first != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(account, first.albumId, Modifier.size(if (television) 128.dp else 80.dp))
                Column(Modifier.weight(1f)) {
                    Text(first.title, maxLines = 2)
                    Text(first.artist, color = muted, maxLines = 1)
                    Key("Play your recap", true) { player.play(review.tracks, 0) }
                }
            }
            if (pageSlide == Slide.Summary) YearTotals(review, television)
            else {
                Text("${review.tracks.size} available top songs")
                if (first != null && home.canEdit) {
                    if (saving) CircularProgressIndicator()
                    else Key("Save private playlist on DN") {
                        if (!saving) {
                            setSaving(true)
                            notice = ""
                            scope.launch {
                                try {
                                    val playlist = home.saveYear(account, review)
                                    ensureActive()
                                    open(playlist)
                                } catch (e: CancellationException) { throw e }
                                  catch (_: SessionExpired) { expired() }
                                  catch (_: PlaylistChanged) { notice = "Playlist changed. Check your DN playlists." }
                                  catch (_: Exception) { notice = "Couldn’t verify the save. Try again." }
                                  finally { setSaving(false) }
                            }
                        }
                    }
                    if (notice.isNotEmpty()) Text(notice)
                }
                if (!television) ShareYear(review)
            }
        } else if (pageSlide == Slide.Months) {
            for (month in review.months) {
                Column(Modifier.fillMaxWidth().recapFocus(television)) {
                    Text(month.name + (if (month.partial) " so far" else "") + " · ${month.plays} plays")
                    month.artist?.let { Text(it, color = muted) }
                    LinearProgressIndicator(progress = { month.plays.toFloat() / review.months.maxOf { it.plays }.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(), color = lime)
                }
            }
        } else {
            if (pageSlide == Slide.New) {
                review.newCount?.let { Text("$it new artists") }
                review.firstDiscovery?.let { Text("First · $it") }
            }
            if (review.estimatedGenres && pageSlide in listOf(Slide.Genres, Slide.Artists))
                Text("Genre plays and minutes estimated from matching top songs.", color = muted)
            val rows = when (pageSlide) {
                Slide.Songs -> review.topSongs
                Slide.Artists -> review.topArtists
                Slide.Albums -> review.albums
                Slide.Genres -> review.genres
                else -> review.discoveries
            }
            if (pageSlide == Slide.Genres && rows.isEmpty()) Text(if (checking) "Checking library…" else "No matching genre tags.")
            rows.forEachIndexed { n, rank ->
                val subtitle = listOfNotNull(rank.artist.ifBlank { null }, "${rank.plays} plays",
                    rank.minutes?.let { "$it min" }, if (pageSlide == Slide.Songs && rank.track == null) "Unavailable" else null).joinToString(" · ")
                val title = "${n + 1}   " + rank.title
                val artist = rank.pin?.takeIf { it.kind == Kind.Artist }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (rank.cover != null || artist != null) Cover(account, rank.cover.orEmpty(),
                        Modifier.size(if (television) 68.dp else 48.dp), artist = artist)
                    if (rank.pin != null || rank.track != null) MusicRow(title, subtitle, false) {
                        auto = false
                        rank.pin?.let(open)
                        rank.track?.let { player.play(listOf(it), 0) }
                    } else Column(Modifier.weight(1f).recapFocus(television)) {
                        Text(title)
                        Text(subtitle, color = muted)
                    }
                }
            }
        }
    }
    if (television) key(slide) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            slideBody(slide, activeIndex)
        }
    } else HorizontalPager(
        state = pagerState,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        userScrollEnabled = !saving,
        verticalAlignment = Alignment.Top
    ) { page ->
        val pageSlide = slides[page]
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            slideBody(pageSlide, page)
        }
    }
}

@Composable
private fun YearTotals(year: ListeningYear, television: Boolean) {
    if (television) Text("${year.summary.plays} plays · ${year.summary.label}", color = lime, style = MaterialTheme.typography.headlineMedium)
    else YearStats(year)
    if (!year.summary.available) {
        Text("Keep listening to unlock a full recap.")
        return
    }
    for (line in listOfNotNull(
        year.minutes?.takeIf { television }?.let { "$it estimated minutes" }, if (year.unknown > 0) "${year.unknown} plays without a length" else null,
        if (television) "${year.artists} artists · ${year.days} listening days" else null, year.songs?.let { "$it songs" },
        year.firstSong?.let { "First play · $it" }, year.streak?.let { "Longest streak · $it days" },
        year.streakDates, year.busiestDay?.let { "Busiest day · $it" }, year.busiestMonth?.let { "Busiest month · $it" },
        if (year.imports) "Includes imported listens" else null, year.through?.let { "Through $it · ${year.zone}" }
    )) Text(line, Modifier.fillMaxWidth().recapFocus(television))
}

@Composable
private fun ReviewYearRow(option: YearSummary, featured: Boolean, select: () -> Unit) {
    val accent = lime
    val shape = RoundedCornerShape(if (featured) 22.dp else 14.dp)
    val base = Modifier.fillMaxWidth().padding(top = if (featured) 16.dp else 10.dp).clip(shape)
    val surface = if (featured) base.background(Brush.linearGradient(listOf(accent.copy(alpha = .16f), panel)))
        else base.background(panel)
    Box(surface.clickable(onClick = select)) {
        if (featured) Canvas(Modifier.matchParentSize()) {
            val radius = size.minDimension * .7f
            val origin = androidx.compose.ui.geometry.Offset(size.width - 32.dp.toPx(), size.height / 2)
            drawCircle(accent.copy(alpha = .07f), radius, origin)
            repeat(10) { i -> drawCircle(accent.copy(alpha = .17f), radius * (.37f + i * .067f), origin, style = Stroke(1.dp.toPx())) }
            drawCircle(accent.copy(alpha = .28f), radius * .26f, origin)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = if (featured) 24.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(option.year.toString(), color = if (featured) accent else lettering, fontWeight = FontWeight.Bold,
                    style = if (featured) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineSmall)
                Text(java.text.NumberFormat.getIntegerInstance().format(option.plays) +
                    (if (option.plays == 1L) " play" else " plays") + " · " + option.label,
                    style = MaterialTheme.typography.bodyMedium, color = if (featured) lettering else muted)
            }
            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(22.dp), tint = lettering)
        }
    }
}

@Composable
private fun YearStats(year: ListeningYear) {
    val stats = buildList {
        add("Song plays" to year.summary.plays)
        if (year.summary.available) {
            add("Artists" to year.artists)
            add("Listening days" to year.days)
            year.minutes?.let { add("Estimated minutes" to it) }
        }
    }
    for (pair in stats.chunked(2)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((label, value) in pair) Column(Modifier.weight(1f).background(lime.copy(alpha = .08f), RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(java.text.NumberFormat.getIntegerInstance().format(value), color = lime,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, color = muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
    Text(year.summary.label, color = muted, style = MaterialTheme.typography.labelLarge)
}

private fun Modifier.recapFocus(television: Boolean) = if (!television) this else composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }.focusable()
        .then(if (focused) Modifier.border(2.dp, lime, RoundedCornerShape(8.dp)) else Modifier)
        .padding(8.dp)
}
