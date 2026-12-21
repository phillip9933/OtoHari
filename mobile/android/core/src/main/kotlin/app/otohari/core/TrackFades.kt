package app.otohari.core

/** Durations use the media clock. An explicit pair of zeroes overrides an enabled default. */
data class TrackFades @JvmOverloads constructor(
    val input: Int = 0, val output: Int = 0,
    // Custom times can both be zero. Keep the time pickers visible in that case.
    val custom: Boolean = input != 0 || output != 0
) {
    companion object {
        val durations = listOf(0, 500, 2000, 4000, 8000)
        fun restore(input: Int, output: Int) = TrackFades(
            input.takeIf { it in durations } ?: 0, output.takeIf { it in durations } ?: 0)
    }
    init { require(input in durations && output in durations && (custom || !enabled)) }
    val enabled get() = input != 0 || output != 0
}

enum class SongTransition {
    Inherit, Off, Custom;

    fun rule(current: TrackFades): TrackFades? = when (this) {
        Inherit -> null
        Off -> TrackFades()
        Custom -> current.copy(custom = true)
    }

    companion object {
        fun mode(rule: TrackFades?) = when {
            rule == null -> Inherit
            rule.custom -> Custom
            else -> Off
        }
    }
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
        else {
            // Different release groups can share both title and artist.
            val group = seed?.album
            val other = next.seed?.album
            if (group != null && other != null && !group.equals(other, true)) return false
            // As in 1.8, a guest credit does not break a continuous album.
            fun Track.credit() = albumArtistName?.trim()?.takeIf { it.isNotEmpty() } ?: artist.trim()
            val name = credit()
            album.isNotBlank() && name.isNotEmpty() && album.equals(next.album, true) && name.equals(next.credit(), true)
        }
    if (!same) return false
    val from = trackNumber ?: return false
    val to = next.trackNumber ?: return false
    val disc = discNumber ?: 1
    val following = next.discNumber ?: 1
    if (from <= 0 || to <= 0 || disc <= 0 || following <= 0) return false
    return disc == following && from == to - 1 || disc == following - 1 && to == 1
}
