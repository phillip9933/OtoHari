package app.otohari.playback

import app.otohari.core.Track
import app.otohari.core.InterfaceLabel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RadioStatus(val message: InterfaceLabel) {
    Finding(InterfaceLabel.FindingSimilar), Failed(InterfaceLabel.AutoplayFailed), Empty(InterfaceLabel.AutoplayEmpty);

    val canRetry get() = this != Finding
}

/** One pending end-of-queue request. A pause, seek, or queue edit revokes it. */
internal class QueueRadio(private val scope: CoroutineScope,
                          private val plan: suspend (List<Track>) -> List<Track>) {
    private var task: Job? = null
    private val state = MutableStateFlow<RadioStatus?>(null)
    val status = state.asStateFlow()
    val waiting get() = task != null

    fun cancel() {
        task?.cancel()
        task = null
        state.value = null
    }

    fun start(queue: List<Track>, stillCurrent: () -> Boolean, append: (List<Track>) -> Unit, failed: () -> Unit) {
        if (waiting || queue.isEmpty()) return
        state.value = RadioStatus.Finding
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val songs = try { plan(queue) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { null }
            ensureActive()
            task = null
            state.value = null
            if (!stillCurrent()) return@launch
            if (songs.isNullOrEmpty()) {
                state.value = if (songs == null) RadioStatus.Failed else RadioStatus.Empty
                failed()
            } else append(songs)
        }
        task = work
        work.start()
    }
}
