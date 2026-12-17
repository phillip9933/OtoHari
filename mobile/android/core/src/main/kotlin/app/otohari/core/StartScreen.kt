package app.otohari.core

/** Decide only on initial entry, after the listener and any requested queue are known. */
enum class StartScreen(val key: String, val title: String) {
    Automatic("automatic", "Automatic"), Home("home", "Home"), Library("library", "Library"),
    Player("player", "Now Playing"), Discover("discover", "Discover");

    fun resolve(offlineLibrary: Boolean, hasSong: Boolean, television: Boolean = false): StartScreen = when (this) {
        Automatic -> if (television && offlineLibrary) Library else Home
        Player -> if (hasSong) Player else Library
        else -> this
    }

    companion object {
        fun restore(key: String?) = entries.find { it.key == key } ?: Automatic
    }
}
