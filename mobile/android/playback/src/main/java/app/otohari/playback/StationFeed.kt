package app.otohari.playback

import app.otohari.core.Station
import app.otohari.core.StationVote
import app.otohari.core.StationResume
import app.otohari.core.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class StationPhase { Ready, Loading, Failed, Exhausted }
data class StationStatus(val station: Station, val phase: StationPhase = StationPhase.Ready)

/** Queue mutations detach the station. A vote supersedes background planning, even if the
 * network layer cannot cancel its current request. Only the player owns queue insertion. */
internal class StationFeed(private val scope: CoroutineScope,
                           private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
                           private val plan: suspend (Station, List<Track>) -> List<Track>) {
    private var task: Job? = null
    private val state = MutableStateFlow<StationStatus?>(null)
    val status = state.asStateFlow()
    val active get() = state.value != null
    val waiting get() = task != null

    private var retryAt = 0L
    var snapshot: StationResume? = null
        private set

    fun restore(saved: StationResume?) {
        task?.cancel()
        task = null
        snapshot = saved
        state.value = saved?.let { StationStatus(it.station, if (it.exhausted) StationPhase.Exhausted else StationPhase.Ready) }
    }

    fun attach(station: Station?) = restore(station?.let { StationResume(it, false) })

    private fun ready(phase: StationPhase) = when (phase) {
        StationPhase.Ready -> true
        StationPhase.Failed -> nowMs() >= retryAt
        else -> false
    }

    fun request(queue: List<Track>, index: Int, vote: StationVote?, retry: Boolean,
                currentIndex: () -> Int, deliver: (List<Track>?, StationVote?) -> Unit) {
        val current = state.value ?: return
        val song = queue.getOrNull(index) ?: return
        if (vote == null && (waiting || !retry && (!ready(current.phase) || queue.lastIndex - index > 5))) return
        if (vote != null && current.station.pattern != null) return
        task?.cancel()
        val proposed = if (vote == null) current.station else current.station.voting(song.id, vote)
        state.value = StationStatus(current.station, StationPhase.Loading)
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val additions = try {
                if (queue.size >= MAX_TRACKS) emptyList() else plan(proposed, queue).take(MAX_TRACKS - queue.size)
            } catch (_: Exception) { null }
            ensureActive()
            task = null
            if (vote != null && currentIndex() != index) {
                restore(snapshot)
                deliver(null, null)
                return@launch
            }
            if (additions == null) retryAt = nowMs() + RETRY_DELAY_MS
            else snapshot = StationResume(proposed, additions.isEmpty())
            state.value = when {
                additions == null -> StationStatus(current.station, StationPhase.Failed)
                additions.isEmpty() -> StationStatus(proposed, StationPhase.Exhausted)
                else -> StationStatus(proposed)
            }
            deliver(additions, vote)
        }
        task = work
        work.start()
    }

    companion object {
        const val MAX_TRACKS = 10_000
        const val RETRY_DELAY_MS = 60_000L
    }
}
