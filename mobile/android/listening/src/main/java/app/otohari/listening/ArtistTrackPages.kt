package app.otohari.listening

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import app.otohari.core.ArtistSection
import app.otohari.core.Track
import app.otohari.core.BrowsePage
import app.otohari.core.BrowseSource
import app.otohari.core.SessionExpired
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One artist overview and revision. Multiple widgets can observe the same in-flight page.
 * The owner cancels the scope on navigation, account change or refresh. */
internal class ArtistTrackPages(
    private val scope: CoroutineScope,
    private val fetch: suspend (BrowseSource) -> BrowsePage,
    private val expired: () -> Unit,
    private val loadRatings: suspend (List<Track>) -> Map<String, Int>
) {
    data class Result(val page: BrowsePage? = null, val failed: Boolean = false,
                      val ratings: Map<String, Int> = emptyMap())
    companion object { const val PREVIEW_COUNT = 5 }

    private val pages = mutableStateMapOf<BrowseSource, Result>()

    @Composable
    fun observe(query: BrowseSource, active: Boolean = true): Result {
        LaunchedEffect(this@ArtistTrackPages, query, active) { if (active) load(query) }
        return pages[query] ?: Result()
    }

    fun retry(query: BrowseSource) {
        if (pages[query]?.failed == true) {
            pages.remove(query)
            load(query)
        }
    }

    fun load(query: BrowseSource) {
        if (query in pages) return
        pages[query] = Result()
        scope.launch {
            try {
                val page = fetch(query)
                pages[query] = Result(page = page)
                if (query.artistSection == ArtistSection.Rated) {
                    val tracks = page.page?.tracks.orEmpty().take(PREVIEW_COUNT)
                    if (tracks.isNotEmpty()) {
                        val ratings = optional(expired) { loadRatings(tracks) }.orEmpty()
                        pages[query] = Result(page = page, ratings = ratings)
                    }
                }
            } catch (error: CancellationException) {
                pages.remove(query)
                throw error
            } catch (_: SessionExpired) {
                expired()
            } catch (_: Exception) {
                pages[query] = Result(failed = true)
            }
        }
    }
}
