package app.otohari.core

import org.junit.Assert.assertEquals
import org.junit.Test

class StartScreenTest {
    @Test fun automaticKeepsHomeAndPlayerNeedsAnActualSong() {
        assertEquals(StartScreen.Automatic, StartScreen.restore("future"))
        for (local in listOf(false, true)) for (song in listOf(false, true)) {
            assertEquals(if (local) StartScreen.Library else StartScreen.Home, StartScreen.Automatic.resolve(local, song, television = true))
            assertEquals(StartScreen.Home, StartScreen.Automatic.resolve(local, song))
            assertEquals(if (song) StartScreen.Player else StartScreen.Library, StartScreen.Player.resolve(local, song))
            for (page in listOf(StartScreen.Home, StartScreen.Library, StartScreen.Discover))
                assertEquals(page, StartScreen.restore(page.key).resolve(local, song))
        }
    }
}
