package app.otohari.core

/** User-visible positions include the playing prefix and unavailable playlist entries. */
class MoveRange internal constructor(val number: Int, val first: Int, val last: Int, private val offset: Int = 0) {
    init { require(first >= 1 && number in first..last) }

    fun shifted(start: Int) = MoveRange(number + start, first + start, last + start, start)

    // The first loaded item may have an absolute number greater than one.
    val startsAfterCurrent get() = first > offset + 1

    fun displayedPosition(index: Int) = index + 1 + offset

    // Step from the current draft. The displayed number includes the played prefix.
    fun step(text: String, delta: Int): String {
        val from = index(text)?.let(::displayedPosition) ?: number
        return (from.toLong() + delta).coerceIn(first.toLong(), last.toLong()).toString()
    }

    // Removing the source shifts its later neighbors left. The old target is
    // the next track for an upward move and the previous track for a downward one.
    fun preview(text: String, language: AppLanguage, entry: (Int) -> String): String? {
        val to = index(text) ?: return null
        val side = if (displayedPosition(to) < number) InterfaceLabel.PlaceBefore else InterfaceLabel.PlaceAfter
        return language[side] + " · " + entry(to)
    }

    fun index(text: String): Int? {
        val digits = text.trim()
        if (digits.isEmpty() || digits.length > last.toString().length || digits.any { it !in '0'..'9' }) return null
        return digits.toIntOrNull()?.takeIf { it in first..last && it != number }?.minus(1 + offset)
    }
}

fun PlaylistDocument.moves(row: PlaylistEntry): MoveRange? {
    if (!canEdit || entries.size < 2) return null
    val index = entries.indexOf(row)
    return if (index < 0) null else MoveRange(index + 1, 1, entries.size)
}
