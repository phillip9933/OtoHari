package app.droppedneedle.mobile;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SmartFadePlanTest {
    @Test public void quietRunsAreMeasuredFromTheBoundaryAndCappedForShortSongs() {
        float[] tail = {.012f, .023f, .035f, .04f, .1f, .02f};
        float[] head = {0, .008f, .03f, .16f};
        assertEquals(700, SmartFadePlan.overlap(tail, head, 10000, 10000, SmartFadePlan.DEFAULT_LIMIT_MS));
        assertEquals(500, SmartFadePlan.overlap(tail, head, 1000, 1200, SmartFadePlan.DEFAULT_LIMIT_MS));
        assertEquals(0, SmartFadePlan.overlap(tail, head, 600, 1200, SmartFadePlan.DEFAULT_LIMIT_MS));
        assertEquals(0, SmartFadePlan.overlap(new float[]{.2f, 0}, new float[]{0, .2f}, 10000, 10000, SmartFadePlan.DEFAULT_LIMIT_MS));
        assertEquals(8000, SmartFadePlan.overlap(new float[80], new float[80], 60000, 60000, SmartFadePlan.DEFAULT_LIMIT_MS));
    }

    @Test public void smartOverlapRespectsSettingAndShorterTrack() {
        float[] quiet = new float[120];
        assertEquals(2000, SmartFadePlan.overlap(quiet, quiet, 60000, 60000, 2000));
        assertEquals(12000, SmartFadePlan.overlap(quiet, quiet, 60000, 60000, 12000));
        assertEquals(5000, SmartFadePlan.overlap(quiet, quiet, 10000, 60000, 12000));
        assertEquals(SmartFadePlan.DEFAULT_LIMIT_MS, SmartFadePlan.limit(3000));
    }

    @Test public void matchingLoudPulsesDoNotTriggerAnOverlap() {
        float[] tail = new float[60], head = new float[60];
        for (int i = 0; i < tail.length; i++) {
            tail[i] = i % 5 == 3 ? .4f : .12f;
            head[i] = i % 5 == 2 ? .4f : .12f;
        }
        assertEquals(0, SmartFadePlan.overlap(tail, head, 6000, 6000, 8000));
    }

    @Test public void mixGainEasesInAndOut() {
        assertEquals(0, SmartFadePlan.incomingGain(-.1), .001f);
        assertEquals(.15625f, SmartFadePlan.incomingGain(.25), .001f);
        assertEquals(.5f, SmartFadePlan.incomingGain(.5), .001f);
        assertEquals(.84375f, SmartFadePlan.incomingGain(.75), .001f);
        assertEquals(1, SmartFadePlan.incomingGain(1.1), .001f);
    }

    @Test public void handoffOnlyAdvancesOverAudioThatBothPlayersHaveReached() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000);
        assertEquals(0, handoff.blend(400, 0, false), .001f);
        assertEquals(.15625f, handoff.blend(650, 250, true), .001f);
        assertEquals(.15625f, handoff.blend(900, 250, false), .001f);
        assertEquals(.5f, handoff.blend(950, 500, true), .001f);
        assertEquals(.5f, handoff.blend(900, 450, true), .001f);
        assertEquals(1, handoff.blend(1000, 1000, true), .001f);
    }

    @Test public void anEndedTailLetsTheIncomingPlayerFinishTheFadeFromItsHeldLevel() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000);
        assertEquals(.5f, handoff.blend(800, 500, true), .001f);
        assertEquals(.5f, handoff.recover(500, false), .001f);
        assertEquals(.5f, handoff.recover(500, false), .001f);
        assertEquals(.75f, handoff.recover(625, true), .001f);
        assertEquals(.75f, handoff.recover(600, true), .001f);
        assertEquals(1, handoff.recover(750, true), .001f);
    }

    @Test public void albumSequencingRequiresAnIdentityAndTrackNumbers() throws Exception {
        JSONObject a = new JSONObject().put("albumId","record").put("trackNumber",3);
        JSONObject b = new JSONObject().put("albumId","record").put("trackNumber",4);
        assertTrue(SmartFadePlan.albumOrder(a,b));
        b.put("trackNumber",1).put("discNumber",2);
        assertTrue(SmartFadePlan.albumOrder(a,b));
        b.put("trackNumber",2);
        assertFalse(SmartFadePlan.albumOrder(a,b));
        b.put("discNumber",1).put("trackNumber",4).put("albumId","another");
        assertFalse(SmartFadePlan.albumOrder(a,b));
        a.remove("albumId"); b.remove("albumId");
        assertFalse(SmartFadePlan.albumOrder(a,b));
        a.put("album","Record").put("artist","Artist");
        b.put("album","Record").put("artist","Artist");
        assertTrue(SmartFadePlan.albumOrder(a,b));
    }

    @Test public void manualEdgesAreIndependentAndRecoverFullLevelOnShortTracks() {
        assertEquals(.2f, SmartFadePlan.manual(100,800,500,0), .001f);
        assertEquals(1f, SmartFadePlan.manual(700,800,500,0), .001f);
        assertEquals(1f, SmartFadePlan.manual(100,800,0,500), .001f);
        assertEquals(.2f, SmartFadePlan.manual(700,800,0,500), .001f);
        assertEquals(1f, SmartFadePlan.manual(400,800,500,500), .001f);
    }
}
