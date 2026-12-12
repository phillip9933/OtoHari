package app.droppedneedle.mobile;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.junit.Test;

public final class PlaybackQueuePlanTest {
    @Test public void validatesRanksAndPendingOccurrencesWithoutCoercion() throws Exception {
        assertTrue(PlaybackQueuePlan.uniqueIndices(new JSONArray("[2,0,1]"), 0, 3));
        assertTrue(PlaybackQueuePlan.uniqueIndices(new JSONArray("[3,2]"), 2, 4));
        assertTrue(PlaybackQueuePlan.uniqueIndices(new JSONArray(), 4, 4));
        for (String invalid : new String[] {"[1]", "[4]", "[2,2]", "[2.5]", "[4294967298]", "[\"2\"]", "[null]"})
            assertFalse(invalid, PlaybackQueuePlan.uniqueIndices(new JSONArray(invalid), 2, 4));
    }
}
