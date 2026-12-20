package app.otohari.core

/** Search the visible order, keeping DN's cursor and the existing list intact. */
class AlphabetJump(val letter: Char) {
    sealed interface Step {
        data class Found(val index: Int) : Step
        data object More : Step
        data object Missing : Step
        data object Stopped : Step
    }

    private var scanned = 0
    private val seen = mutableSetOf<String>()

    fun advance(count: Int, next: String?, title: (Int) -> String): Step {
        for (i in scanned until count) if (initial(title(i)) == letter) return Step.Found(i)
        if (next == null) return Step.Missing
        // Never spin on a broken cursor or an empty page. Leave manual Load more available.
        if (count <= scanned || seen.size >= 256 || !seen.add(next)) return Step.Stopped
        scanned = count
        return Step.More
    }

    companion object {
        const val letters = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        fun initial(title: String): Char {
            val c = DownloadSearch.fold(title.trimStart().take(8)).firstOrNull()
            return if (c != null && c in 'a'..'z') c.uppercaseChar() else '#'
        }
        fun enabled(sort: LibrarySort, count: Int) = count > 30 && when (sort.field) {
            LibraryField.AlbumTitle, LibraryField.ArtistName, LibraryField.Genre,
            LibraryField.TrackTitle, LibraryField.Album, LibraryField.Artist -> true
            else -> false
        }
        fun index(fraction: Float) = (fraction * letters.length).toInt().coerceIn(0, letters.lastIndex)
    }
}
