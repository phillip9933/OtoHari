package app.otohari.playback;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.Collections;
import org.junit.Test;

public class ConversionSourceTest {
    @Test public void timeSeekAndReadRetryKeepTheSameOrigin() throws IOException {
        ConversionSource.Timeline first = new ConversionSource.Timeline(180000000L);
        long base = first.getSeekPoints(95123000).first.position;
        assertTrue(base > 0);
        assertEquals(95123L, first.startMs(base + 65536));
        assertEquals(base, first.base(base + 65536));
        assertEquals(base, first.getSeekPoints(95123000).first.position);
        assertNotEquals(base, first.getSeekPoints(17000000).first.position);
        assertEquals(0L, first.startMs(10000));
        assertThrows(IOException.class, () -> new ConversionSource.Timeline(0L).startMs(base));
    }

    @Test public void liveConversionDurationIsLookedUpOnce() {
        ConversionSource.Timeline timeline = new ConversionSource.Timeline(-1L);
        timeline.recoverDuration(null, ignored -> 88000000L);
        timeline.recoverDuration(null, ignored -> { throw new AssertionError(); });
        assertEquals(88000000L, timeline.getDurationUs());
        assertTrue(ConversionSource.converted(Collections.singletonMap("accept-ranges", Collections.singletonList("None"))));
        assertFalse(ConversionSource.converted(Collections.singletonMap("Accept-Ranges", Collections.singletonList("bytes"))));
    }
}
