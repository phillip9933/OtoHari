package app.otohari.listening

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.PreviewState
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keep the original queue (including Auto and server paging) intact during auditions. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun MediaSession.followPreviews(library: LibraryPlayer, scope: CoroutineScope): Job = scope.launch {
    val queue = player
    var transport: PreviewTransport? = null
    fun restore() {
        val active = transport ?: return
        transport = null
        active.detach()
        if (player === active) player = queue
    }
    try {
        library.preview.status.map { if (it?.playing == true) it.copy(position = 0) else it }
            .distinctUntilChanged().collect { sample ->
                if (sample == null) restore()
                else if (transport == null) {
                    val active = PreviewTransport(library)
                    transport = active
                    player = active
                } else transport?.refresh()
            }
    } finally {
        restore()
    }
}

private val PreviewState.ready get() = !loading && !failed && !expired && index in clips.indices && length > 0

/** A controller sees only display metadata. Audio, URLs and listening history stay with their owners. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PreviewTransport(private val library: LibraryPlayer) :
    SimpleBasePlayer(library.player.applicationLooper), Player.Listener {
    private var attached = true
    private var reportedSeek: app.otohari.playback.PreviewSeek? = null
    private val preview get() = library.preview
    private val sample get() = if (attached) preview.status.value else null

    init { library.player.addListener(this) }

    fun detach() {
        attached = false
        library.player.removeListener(this)
    }

    fun refresh() = invalidateState()

    override fun onEvents(player: Player, events: Player.Events) {
        if (sample?.ready == false) refresh()
    }

    override fun getState(): State {
        val value = sample ?: return State.Builder().build()
        val commands = Player.Commands.Builder().addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE, Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP)
        val state = State.Builder()
        if (!value.ready) {
            // While waiting for the first bytes, the underlying song may still be audible.
            // Allow stopping it, but never expose its seek or queue controls.
            val main = library.player
            val song = library.current
            if (song != null) state.setPlaylist(listOf(entry(-1, song.title, song.artist)))
                .setPlaybackState(Player.STATE_READY)
                .setPlayWhenReady(main.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setContentPositionMs { main.currentPosition }
            return state.setAvailableCommands(commands.build()).build()
        }
        commands.addAll(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_BACK)
        if (value.index > 0) commands.addAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        if (value.index < value.clips.lastIndex)
            commands.addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        // The controller advances its own clock. Publish each jump once, never ticker updates.
        value.seek?.takeIf { it !== reportedSeek }?.let {
            reportedSeek = it
            state.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, it.position)
        }
        return state.setAvailableCommands(commands.build())
            .setPlaylist(value.clips.mapIndexed { index, clip ->
                entry(index, clip.title, clip.artist, value.length.takeIf { index == value.index })
            })
            .setCurrentMediaItemIndex(value.index)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(value.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setSeekForwardIncrementMs(5000).setSeekBackIncrementMs(5000)
            .setContentPositionMs { sample?.position ?: 0L }.build()
    }

    private fun entry(index: Int, title: String, artist: String, length: Long? = null): MediaItemData {
        val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setAlbumTitle(if (index >= 0) "Preview" else null).build()
        val item = MediaItem.Builder().setMediaId("preview-$index").setMediaMetadata(metadata).build()
        return MediaItemData.Builder(index).setMediaItem(item).setMediaMetadata(metadata)
            .setIsSeekable(length != null).setDurationUs(length?.times(1000) ?: C.TIME_UNSET).build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = Futures.immediateVoidFuture().also {
        val value = sample ?: return@also
        if (value.ready) {
            if (playWhenReady) preview.resume() else preview.pause()
        } else if (!playWhenReady) {
            library.cancelPlayRequest()
            library.player.pause()
            if (value.loading) preview.close()
        }
    }

    override fun handleStop() = handleSetPlayWhenReady(false)

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = Futures.immediateVoidFuture().also {
        val value = sample?.takeIf { it.ready } ?: return@also
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> preview.skip(1)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> preview.skip(-1)
            Player.COMMAND_SEEK_BACK -> preview.skipSeconds(-5)
            Player.COMMAND_SEEK_FORWARD -> preview.skipSeconds(5)
            else -> if (mediaItemIndex != value.index) preview.select(mediaItemIndex)
                else preview.seek(positionMs.coerceAtLeast(0).toFloat() / value.length)
        }
    }
}
