package app.otohari.core

/** Durations use the media clock. An explicit pair of zeroes overrides an enabled default. */
data class TrackFades(val input: Int = 0, val output: Int = 0) {
    companion object {
        val durations = listOf(0, 500, 2000, 4000, 8000)
        fun restore(input: Int, output: Int) = TrackFades(
            input.takeIf { it in durations } ?: 0, output.takeIf { it in durations } ?: 0)
    }
    init { require(input in durations && output in durations) }
    val enabled get() = input != 0 || output != 0
}

data class FadeProfile(val defaults: TrackFades = TrackFades(), val songs: Map<String, TrackFades> = emptyMap()) {
    fun resolve(id: String) = songs[id] ?: defaults
    fun changing(id: String?, pair: TrackFades?) = when {
        id == null -> copy(defaults = pair ?: TrackFades())
        pair == null -> copy(songs = songs - id)
        else -> copy(songs = songs + (id to pair))
    }
}

/** Preserve a natural album join, including compilations and multi-disc releases.
 * A numeric track position is required. Never infer the order from queue indices alone. */
fun Track.continuesAlbum(next: Track, shuffled: Boolean): Boolean {
    if (shuffled || id == next.id) return false
    val same = if (albumId.isNotBlank() && next.albumId.isNotBlank()) albumId == next.albumId
        else album.isNotBlank() && artist.isNotBlank() && album.equals(next.album, true) && artist.equals(next.artist, true)
    if (!same) return false
    val from = trackNumber ?: return false
    val to = next.trackNumber ?: return false
    val disc = discNumber ?: 1
    val following = next.discNumber ?: 1
    if (from <= 0 || to <= 0 || disc <= 0 || following <= 0) return false
    return disc == following && from == to - 1 || disc == following - 1 && to == 1
}
