package app.droppedneedle.mobile;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class SongTransitionTest {
    @Test public void independentTimesIncludeSilenceAndInheritance() {
        for (int in : new int[] {0, 500, 8000}) for (int out : new int[] {0, 2000, 4000}) {
            int stored = PlaybackFades.encodeSongRule("custom", in, out);
            assertEquals(in, PlaybackFades.songEdge(stored, true, 500));
            assertEquals(out, PlaybackFades.songEdge(stored, false, 8000));
        }
        assertEquals(8000, PlaybackFades.songEdge(PlaybackFades.encodeSongRule("inherit", 0, 0), false, 8000));
        assertEquals(0, PlaybackFades.songEdge(PlaybackFades.encodeSongRule("off", 500, 0), true, 500));
    }
    @Test(expected = IllegalArgumentException.class) public void rejectsUnsupportedDuration() {
        PlaybackFades.encodeSongRule("custom", 99, 0);
    }
}
