package app.otohari.listening

import android.view.KeyEvent
import app.otohari.playback.LibraryPlayer

/** A remote may reach the focused view or the system session. Consume both
 * edges once recognized and never let a held Next key run through a queue. */
internal enum class MediaPress {
    Consume, Toggle, Play, Pause, Next, Previous, Forward, Rewind;

    companion object {
        fun resolve(code: Int, down: Boolean, repeat: Int): MediaPress? {
            val press = when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Toggle
                KeyEvent.KEYCODE_MEDIA_PLAY -> Play
                KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> Pause
                KeyEvent.KEYCODE_MEDIA_NEXT -> Next
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Previous
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Forward
                KeyEvent.KEYCODE_MEDIA_REWIND -> Rewind
                else -> return null
            }
            if (!down) return Consume
            if (repeat == 0) return press
            return if ((press == Forward || press == Rewind) && repeat % 4 == 0) press else Consume
        }
    }
}

internal fun LibraryPlayer.mediaKey(event: KeyEvent): Boolean {
    val press = MediaPress.resolve(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount) ?: return false
    if (press == MediaPress.Consume) return true
    val sample = preview.status.value
    // Next joins pending requests. Toggle must see the request before deciding whether to resume.
    if (sample != null || (press != MediaPress.Next && press != MediaPress.Toggle)) cancelPlayRequest()
    if (sample != null && (sample.loading || sample.failed || sample.expired || sample.clips.isEmpty())) {
        // Even an unavailable clip owns the dialog. Never seek or start the queue underneath.
        when (press) {
            MediaPress.Pause, MediaPress.Toggle -> {
                if (sample.loading) preview.close()
                player.pause()
            }
            MediaPress.Next -> preview.skip(1)
            MediaPress.Previous -> preview.skip(-1)
            else -> Unit
        }
    } else if (sample != null) {
        when (press) {
            MediaPress.Play -> preview.resume()
            MediaPress.Pause -> preview.pause()
            MediaPress.Toggle -> preview.toggle()
            MediaPress.Next -> preview.skip(1)
            MediaPress.Previous -> preview.skip(-1)
            MediaPress.Forward -> preview.skipSeconds(5)
            MediaPress.Rewind -> preview.skipSeconds(-5)
            MediaPress.Consume -> Unit
        }
    } else {
        when (press) {
            MediaPress.Play -> resume()
            MediaPress.Pause -> player.pause()
            MediaPress.Toggle -> toggle()
            MediaPress.Next -> next()
            MediaPress.Previous -> previous()
            MediaPress.Forward, MediaPress.Rewind -> {
                val forward = press == MediaPress.Forward
                if (player.playbackState == androidx.media3.common.Player.STATE_IDLE && speakers?.connected != true) {
                    val delta = if (forward) player.seekForwardIncrement else -player.seekBackIncrement
                    seekPosition(player.currentPosition + delta)
                } else if (forward) player.seekForward() else player.seekBack()
            }
            MediaPress.Consume -> Unit
        }
    }
    return true
}
