package app.droppedneedle.mobile;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SmartFadePlanTest {
    @Test public void aManualOutroStartsAtFullLevelAfterTheSmartIntro() {
        int fadeOut = SmartFadePlan.fadeOutAfterIntro(8_000, 4_000, 2_000);
        assertEquals(1f, SmartFadePlan.manual(2_000, 4_000, 0, fadeOut), .0001f);
        assertEquals(.5f, SmartFadePlan.manual(3_000, 4_000, 0, fadeOut), .0001f);
        assertEquals(500, SmartFadePlan.fadeOutAfterIntro(500, 4_000, 2_000));
    }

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

    @Test public void unrelatedTracksKeepTheirCombinedPowerThroughAnOverlap() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000, 500, 500);
        for (int elapsed = 0; elapsed <= 1000; elapsed += 25) {
            SmartFadePlan.Levels levels = handoff.blend(elapsed, true, true, .25f, .30f);
            assertEquals("Power at " + elapsed, 1f,
                    levels.outgoing * levels.outgoing + levels.incoming * levels.incoming, .001f);
        }
    }

    @Test public void fullScalePeaksCannotSumAboveUnityButPlaybackVolumeLeavesHeadroom() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000, 500, 500);
        handoff.blend(0, true, true, 1, 1);
        SmartFadePlan.Levels loud = handoff.blend(500, true, true, 1, 1);
        assertEquals(.5f, loud.outgoing, .001f);
        assertEquals(.5f, loud.incoming, .001f);
        SmartFadePlan.Levels quieter = handoff.blend(500, true, true, .65f, .65f);
        assertEquals(Math.sqrt(.5), quieter.outgoing, .001);
        assertEquals(Math.sqrt(.5), quieter.incoming, .001);
        assertEquals(.7f, SmartFadePlan.peak(new float[]{.2f, .7f, .5f, 1}, 290), .001f);
    }

    @Test public void aBufferingIncomingTrackLeavesTheRemainingTailAtFullLevel() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000, 500, 500);
        assertSame(SmartFadePlan.Levels.OUTGOING_ONLY, handoff.blend(400, true, false, .2f, .2f));
        SmartFadePlan.Levels started = handoff.blend(650, true, true, .2f, .2f);
        assertEquals(0f, started.incoming, 0f);
        assertTrue(handoff.blend(825, true, true, .2f, .2f).incoming > .6f);
        assertSame(SmartFadePlan.Levels.OUTGOING_ONLY, handoff.blend(900, true, false, .2f, .2f));
        assertEquals(0f, handoff.blend(950, true, true, .2f, .2f).incoming, 0f);
        assertSame(SmartFadePlan.Levels.INCOMING_ONLY, handoff.blend(1000, true, true, .2f, .2f));
    }

    @Test public void anEndedOrUnavailableTailSetsFullLevelBeforeTheIncomingTrackResumes() {
        SmartFadePlan.Handoff handoff = new SmartFadePlan.Handoff(1000, 500, 500);
        assertTrue(handoff.blend(200, true, true, .2f, .2f).incoming < .5f);
        assertSame(SmartFadePlan.Levels.INCOMING_ONLY, handoff.blend(0, false, false, .2f, .2f));
        assertSame(SmartFadePlan.Levels.INCOMING_ONLY, handoff.blend(0, false, true, .2f, .2f));
    }

    @Test public void steadyQuietMusicIsNotSilence() {
        float[] master = new float[80];
        java.util.Arrays.fill(master, .06f);
        assertEquals(0, SmartFadePlan.overlap(master, master, 30000, 30000, 8000));
        assertEquals(200, SmartFadePlan.quiet(new float[]{.002f, .002f, .006f}));
    }

    @Test public void asymmetricEdgesProtectTheStrongSideEvenWhenTheIncomingPlayerIsLate() {
        for (int delay : new int[]{0, 100, 500, 1500}) {
            SmartFadePlan.Handoff intro = new SmartFadePlan.Handoff(5000, 5000, 0);
            SmartFadePlan.Handoff ending = new SmartFadePlan.Handoff(5000, 0, 5000);
            for (SmartFadePlan.Handoff handoff : new SmartFadePlan.Handoff[]{intro, ending}) {
                handoff.blend(delay, true, false, .4f, .4f);
                assertEquals(0f, handoff.blend(delay, true, true, .4f, .4f).incoming, 0f);
            }
            assertEquals(1f, intro.blend(delay + 100, true, true, .4f, .4f).incoming, 0f);
            assertEquals(1f, ending.blend(4800, true, true, .4f, .4f).outgoing, 0f);
            assertEquals(0f, ending.blend(5000, true, true, .4f, .4f).outgoing, 0f);
        }
    }

    @Test public void aLatePlanCanDetectThatTheExistingManualTailHasAlreadyStarted() {
        assertFalse(SmartFadePlan.manualTailStarted(450, 800, 500, 350));
        assertTrue(SmartFadePlan.manualTailStarted(500, 800, 500, 350));
        assertFalse(SmartFadePlan.manualTailStarted(799, 800, 500, 0));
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
