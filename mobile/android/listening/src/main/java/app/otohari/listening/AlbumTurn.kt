package app.otohari.listening

import android.graphics.Bitmap
import androidx.compose.runtime.*
import app.otohari.core.*
import kotlinx.coroutines.*

/** One first-page read for the drag and the destination. Scoped to a signed-in library. */
internal class AlbumTurn(private val scope: CoroutineScope, private val session: DroppedNeedle.Session) {
    private var preview: Read? = null
    private var incoming: Read? = null

    // A gesture may finish before the image is decoded. Keep its work on the
    // library scope, independently of the first page and either composition.
    inner class Artwork {
        val bitmap = mutableStateOf<Bitmap?>(null)
        private var job: Job? = null
        private var cancelled = false

        fun start(load: suspend () -> Unit) {
            if (!cancelled && job == null) job = scope.launch { load() }
        }

        fun cancel() {
            cancelled = true
            job?.cancel()
        }
    }

    inner class Read(val album: Pin) {
        val artwork = Artwork()
        var revision = -1
        var page by mutableStateOf<BrowsePage?>(null)
        // An unsuccessful preview must not cancel the parent composition.
        lateinit var request: Deferred<Result<BrowsePage>>
            private set

        fun start() {
            request = scope.async {
                try {
                    Result.success(BrowsePage(session.open(album)).also { page = it })
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { Result.failure(e) }
            }
        }

        fun cancel() {
            request.cancel()
            artwork.cancel()
        }
    }

    @Composable
    fun preview(pin: Pin): Read {
        val ticket = remember(this, pin.key) { Read(pin) }
        DisposableEffect(ticket) {
            preview = ticket
            ticket.start()
            onDispose {
                if (preview === ticket) {
                    preview = null
                    ticket.cancel()
                }
            }
        }
        return ticket
    }

    fun commit(pin: Pin, revision: Int): BrowsePage? {
        val ticket = preview?.takeIf { it.album.key == pin.key } ?: return null
        preview = null
        incoming?.cancel()
        ticket.revision = revision
        incoming = ticket
        return ticket.page
    }

    fun artwork(pin: Pin, revision: Int) =
        incoming?.takeIf { it.revision == revision && it.album.key == pin.key }?.artwork

    fun committed(revision: Int) = incoming?.revision == revision

    fun discard(revision: Int) {
        val ticket = incoming?.takeIf { it.revision == revision } ?: return
        incoming = null
        ticket.cancel()
    }

    suspend fun load(pin: Pin?, revision: Int): BrowsePage? {
        val ticket = incoming?.takeIf { it.revision == revision && it.album.key == pin?.key } ?: return null
        // The artwork may still be pending. Navigation disposes both via discard.
        return ticket.request.await().getOrThrow()
    }
}
