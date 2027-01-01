package app.otohari.core

enum class QueuePlacement { Next, UpNext, End }

/** Ranks identify occurrences. -1 is an unplayed pick and 0 is a fixed slot
 * (manual edit or consumed pick). Shuffle preserves both positions. */
@ConsistentCopyVisibility
data class UpcomingOrder internal constructor(val shuffled: Boolean, internal val ranks: List<Int>) {
    constructor(count: Int) : this(false, List(count) { it + 1 })

    internal fun valid(count: Int) = ranks.size == count && ranks.all { it in -1..1000000000 } &&
        ranks.count { it > 0 } == ranks.filter { it > 0 }.distinct().size

    val count get() = ranks.size

    // Evict only a played prefix, at a real page boundary. Repeat All needs its original loop.
    fun removableHistory(current: Int, adding: Int, windowStart: Int, repeatAll: Boolean): Int {
        if (current !in ranks.indices || current <= 50 || adding <= 0 || repeatAll ||
            windowStart == 0 && count + adding <= 2_000 || windowStart > 1_000_000_000 - current) return 0
        return current - 50
    }

    fun dropHistory(count: Int) = if (count == 0) this else copy(ranks = ranks.drop(count))

    fun picked(index: Int) = ranks.getOrNull(index) == -1

    // Pending picks can be noncontiguous. A manually moved next song is fixed too.
    internal fun allowsMixAfter(current: Int, size: Int) =
        current in ranks.indices && count == size && ranks.getOrNull(current + 1) != 0 &&
            insertion(current, QueuePlacement.UpNext) == current + 1

    enum class Group { Picks, Original }

    /** Only label transitions after the playing occurrence, including noncontiguous picks. */
    fun heading(position: Int, current: Int): Group? {
        if (current !in ranks.indices || position !in ranks.indices || position <= current) return null
        val previous = position > current + 1 && picked(position - 1)
        return when {
            picked(position) == previous -> null
            previous -> Group.Original
            else -> Group.Picks
        }
    }

    fun insertion(current: Int, placement: QueuePlacement): Int {
        val start = queueInsertion(ranks.size, current, placement != QueuePlacement.End)
        return if (placement == QueuePlacement.UpNext) maxOf(start, ranks.lastIndexOf(-1) + 1) else start
    }

    /** A selection made while browsing follows normal track advances, never a replacement queue. */
    fun pickPosition(origin: Long, queueID: Long, size: Int, current: Int, streamingRadio: Boolean,
                     placement: QueuePlacement): Int? {
        if (origin != queueID || streamingRadio || size != count || current !in ranks.indices) return null
        return insertion(current, placement)
    }

    fun destination(current: Int, from: Int): Int? {
        if (current !in ranks.indices || from !in ranks.indices || from <= current || picked(from)) return null
        val end = insertion(current, QueuePlacement.UpNext)
        return if (from < end) end - 1 else end
    }

    fun consumed(through: Int): UpcomingOrder {
        if (through !in ranks.indices) return this
        val first = ranks.indexOf(-1)
        if (first !in 0..through) return this
        return copy(ranks = ranks.toMutableList().apply {
            for (i in first..through) if (this[i] == -1) this[i] = 0
        })
    }

    fun canToggle(current: Int) = current in ranks.indices && (shuffled ||
        ((current + 1) until ranks.size).asSequence().filter { ranks[it] > 0 }.take(2).count() == 2)

    // Ranks are only needed on disk when a shuffle or an explicit placement exists.
    fun snapshot() = takeIf { shuffled || ranks.any { rank -> rank <= 0 } }

    fun toggle(current: Int, draw: ((List<Int>) -> List<Int>)? = null): Pair<UpcomingOrder, List<Int>>? {
        if (!canToggle(current)) return null
        val positions = ranks.indices.filter { it > current && ranks[it] > 0 }
        val sources = if (shuffled) positions.sortedBy { ranks[it] } else draw?.invoke(positions) ?: permutation(positions)
        require(sources.size == positions.size && sources.toSet() == positions.toSet())
        val plan = ranks.indices.toMutableList()
        positions.forEachIndexed { i, position -> plan[position] = sources[i] }
        val next = if (shuffled) plan.map { ranks[it] } else plan.map { if (ranks[it] <= 0) ranks[it] else it + 1 }
        return UpcomingOrder(!shuffled, next) to plan
    }

    /** Keep the paging cursor unchanged. Newly received pages can be restored independently. */
    fun page(count: Int): Pair<UpcomingOrder, List<Int>> {
        val indices = List(count) { it }
        val order = if (shuffled) permutation(indices) else indices
        val last = maxOf(0, ranks.maxOrNull() ?: 0)
        return copy(ranks = ranks + order.map { last + it + 1 }) to order
    }

    fun inserted(at: Int, count: Int, playNext: Boolean): UpcomingOrder {
        val last = maxOf(0, ranks.maxOrNull() ?: 0)
        return copy(ranks = ranks.toMutableList().apply {
            addAll(at, List(count) { if (playNext) -1 else last + it + 1 })
        })
    }

    fun moved(from: Int, to: Int, prioritize: Boolean = false) = copy(ranks = ranks.toMutableList().apply {
        val wasPicked = removeAt(from) == -1
        add(to, if (prioritize || wasPicked) -1 else 0)
    })
    fun removed(at: Int) = copy(ranks = ranks.toMutableList().apply { removeAt(at) })
    internal fun kept(indices: List<Int>) = copy(ranks = indices.map { ranks[it] })

    private fun permutation(values: List<Int>): List<Int> {
        if (values.size < 2) return values
        val result = values.shuffled()
        return if (result != values) result else values.drop(1) + values.first()
    }
}

/** An open remote menu belongs to one occurrence, even when consecutive songs are identical. */
class UpcomingEdit private constructor(val position: Int, val current: Int, private val occurrence: Long,
                                       private val songs: List<Track>, private val order: UpcomingOrder,
                                       private val wholeQueue: Boolean) {
    private val first get() = if (wholeQueue) 0 else current + 1
    val song get() = songs[position]
    fun entry(index: Int) = songs[index].let { it.title + " · " + it.artist }
    val moves get() = MoveRange(position + 1, first + 1, songs.size)
    val playNext get() = (current + 1).takeIf { position > it }
    val afterPicks get() = order.destination(current, position)
    val up get() = (position - 1).takeIf { it >= first }
    val down get() = (position + 1).takeIf { it < songs.size }

    fun matches(now: Int, token: Long, queue: List<Track>, latest: UpcomingOrder) =
        current == now && occurrence == token && order == latest && songs == queue

    /** Move the playing occurrence with its clock. Only removing that occurrence selects a new song. */
    data class Change(val queue: List<Track>, val order: UpcomingOrder, val index: Int?, val replaceCurrent: Boolean)

    fun change(to: Int?, prioritize: Boolean = false): Change? {
        if (prioritize && (position <= current || to == null || to <= current)) return null
        if (to != null && (to !in first..songs.lastIndex || to == position && !prioritize)) return null
        val result = songs.toMutableList()
        val song = result.removeAt(position)
        if (to != null) result.add(to, song)
        val selected = when {
            result.isEmpty() -> null
            position == current -> to ?: minOf(current, result.lastIndex)
            position < current && (to == null || to >= current) -> current - 1
            position > current && to != null && to <= current -> current + 1
            else -> current
        }
        val ranks = if (to == null) order.removed(position) else order.moved(position, to, prioritize)
        return Change(result, if (selected == null) UpcomingOrder(0) else ranks.consumed(selected),
            selected, position == current && to == null)
    }

    companion object {
        // The compact Up next menu stays restricted to upcoming songs.
        fun open(position: Int, current: Int, occurrence: Long, songs: List<Track>, order: UpcomingOrder,
                 wholeQueue: Boolean = false) =
            if (current in songs.indices && position in songs.indices && (wholeQueue || position > current) && order.count == songs.size)
                UpcomingEdit(position, current, occurrence, songs, order, wholeQueue) else null
    }
}
