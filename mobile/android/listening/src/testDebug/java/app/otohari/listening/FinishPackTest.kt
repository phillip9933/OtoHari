package app.otohari.listening

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class FinishPackTest {
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    @Test fun onlyTheExpectedBytesAreAccepted() {
        assertArrayEquals("abc".toByteArray(), "abc".byteInputStream().checkedArt(3, sha) {})
        for (sample in listOf("", "ab", "abcd", "xyz")) {
            assertThrows(IllegalStateException::class.java) { sample.byteInputStream().checkedArt(3, sha) {} }
        }
    }
    @Test fun interruptedUpdatesStopBeforeStorage() {
        assertThrows(CancellationException::class.java) {
            "abc".byteInputStream().checkedArt(3, sha) { throw CancellationException() }
        }
    }
}
