package app.otohari.playback;

import app.otohari.playback.SmartFadePlan.Handoff;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static app.otohari.playback.SmartFadePlan.*;

public final class SmartFadePlanTest {
    private static float[] bins(float value) {
        float[] result = new float[80];
        Arrays.fill(result, value);
        return result;
    }

    private static Edge edge(int silence, int soft) {
        float[] rms = bins(.13f);
        Arrays.fill(rms, 0, silence / 100, .0005f);
        Arrays.fill(rms, silence / 100, (silence + soft) / 100, .02f);
        return new Edge(60_000, rms, bins(.1f), 0., 1);
    }

    private static SmartFadePlan plan(int tail, int head, int max) {
        return new SmartFadePlan(edge(0, tail), edge(0, head), max);
    }

    private static Levels at(Handoff fade, long at) {
        return fade.blend(at, at, at, true, true, 1, 1);
    }

    @Test public void wholeSilentWindowLeavesRoomForSpliceWithinMeasuredAudio() {
        Edge blank = new Edge(180_000, new float[60], new float[60], null, 1);
        SmartFadePlan tail = new SmartFadePlan(blank, edge(0, 0), 2000);
        assertEquals(5920, tail.tail.duration - tail.tailEndMs + tail.overlapMs);
        assertEquals(20, tail.overlapMs);
        SmartFadePlan head = new SmartFadePlan(edge(0, 0), blank, 2000);
        assertEquals(5900, head.headStartMs);
        assertEquals(20, head.overlapMs);
        assertEquals(0, new SmartFadePlan(blank, blank, 2000).overlapMs);
        Edge missing = new Edge(180_000, new float[0], new float[0], null, 1);
        assertEquals(0, new SmartFadePlan(missing, edge(0, 0), 2000).overlapMs);
    }

    @Test public void untaggedDitherNeedsEveryPeakBelowTheFloorBeforeAndAfterGain() {
        float[] levels = new float[60], peaks = new float[60];
        Arrays.fill(levels, 1f / 32768);
        Arrays.fill(peaks, 2f / 32768);
        Edge quiet = new Edge(28_000, levels, peaks, null, 1);
        SmartFadePlan tail = new SmartFadePlan(quiet, edge(0, 0), 2000);
        assertEquals(5920, tail.tail.duration - tail.tailEndMs + tail.overlapMs);
        assertEquals(20, tail.overlapMs);
        assertEquals(5900, new SmartFadePlan(edge(0, 0), quiet, 2000).headStartMs);
        assertEquals(0, new SmartFadePlan(quiet, quiet, 2000).overlapMs);
        assertEquals(0, new Edge(28_000, levels, peaks, null, 2).silenceMs);
        peaks[10] = 3f / 32768;
        assertEquals(0, new Edge(28_000, levels, peaks, null, 1).silenceMs);
        assertEquals(0, new Edge(28_000, levels, peaks, null, .5).silenceMs);
    }

    @Test public void compressedSilenceKeepsSpliceWithReplayGainButProtectsPeaks() {
        float[] levels = new float[60], peaks = new float[60];
        Arrays.fill(levels, .00032f);
        Arrays.fill(peaks, 48f / 32768);
        Edge quiet = new Edge(28_000, levels, peaks, -6., 1);
        SmartFadePlan tail = new SmartFadePlan(quiet, edge(0, 0), 2000);
        assertEquals(5920, tail.tail.duration - tail.tailEndMs + tail.overlapMs);
        assertEquals(20, tail.overlapMs);
        assertEquals(5900, new SmartFadePlan(edge(0, 0), quiet, 2000).headStartMs);
        assertEquals(0, new SmartFadePlan(quiet, quiet, 2000).overlapMs);
        Edge louder = new Edge(28_000, levels, peaks, -6., 2);
        assertEquals(0, new SmartFadePlan(louder, edge(0, 0), 2000).overlapMs);
        peaks[17] = .03f;
        Edge spike = new Edge(28_000, levels, peaks, -6., 1);
        assertEquals(0, new SmartFadePlan(spike, edge(0, 0), 2000).overlapMs);
    }

    @Test public void delayedCutOnlyAppliesInsideMeasuredTrailingSilence() {
        SmartFadePlan cut = new SmartFadePlan(edge(3000, 0), edge(0, 0), 2000);
        assertEquals(20, cut.overlapMs);
        assertTrue(cut.canStart(45, 80));
        assertFalse(cut.canStart(81, 80));
        assertFalse(cut.canStart(-1, 80));
        assertFalse(new SmartFadePlan(edge(0, 0), edge(3000, 0), 2000).canStart(45, 80));
        assertFalse(plan(0, 0, 2000).canStart(0, 80));
    }

    @Test public void quietMasterWithPositiveReplayGain() {
        Edge edge = new Edge(60_000, bins(.05f), bins(.1f), 6., 2);
        assertEquals(0, edge.silenceMs);
        assertEquals(0, edge.softMs);
    }

    @Test public void loudMasterWithNegativeReplayGain() {
        float[] head = bins(.40f);
        Arrays.fill(head, 0, 30, .08f);
        Edge edge = new Edge(60_000, head, bins(.6f), -10., .316);
        assertEquals(0, edge.silenceMs);
        assertEquals(3000, edge.softMs);
    }

    @Test public void longAmbientIntroExceedingEdgeWindow() {
        Edge edge = new Edge(60_000, bins(.03f), bins(.1f), -6., .5);
        assertEquals(8000, edge.softMs);
    }

    @Test public void pureSilenceTrimmedNotMutedAsMusic() {
        float[] rms = bins(.13f);
        Arrays.fill(rms, 0, 15, .0002f);
        Arrays.fill(rms, 15, 35, .02f);
        SmartFadePlan plan = new SmartFadePlan(edge(1200, 2000), new Edge(60_000, rms, bins(.1f), 0., 1), 8000);
        assertEquals(1200, plan.tail.silenceMs);
        assertEquals(2000, plan.tail.softMs);
        assertEquals(1500, plan.head.silenceMs);
        assertEquals(2000, plan.head.softMs);
        assertEquals(1500, plan.headStartMs);
        assertEquals(4000, plan.overlapMs);
    }

    @Test public void softToSoftPreservesFullIntroAndOutro() {
        SmartFadePlan plan = plan(4000, 3000, 8000);
        assertEquals(7000, plan.overlapMs);
        Handoff fade = plan.begin();
        for (int time : new int[]{200, 5500}) {
            Levels levels = at(fade, time);
            assertEquals(1, levels.outgoing, 0);
            assertEquals(1, levels.incoming, 0);
        }
        Levels taper = at(fade, 6250);
        assertEquals(.707, taper.outgoing, .001);
        assertEquals(1, taper.incoming, 0);
        assertSame(Levels.INCOMING_ONLY, at(fade, 7000));
    }

    @Test public void softToPunchyProtectsOpeningTransient() {
        float[] tail = bins(.13f);
        Arrays.fill(tail, 0, 25, .01f);
        Arrays.fill(tail, 25, 40, .024f);
        SmartFadePlan plan = new SmartFadePlan(new Edge(60_000, tail, bins(.1f), 0., 1), edge(0, 0), 8000);
        assertEquals(2500, plan.overlapMs);
        Handoff fade = plan.begin();
        Levels opening = at(fade, 50);
        assertEquals(1, opening.incoming, 0);
        assertTrue(opening.outgoing > .99f);
        Levels middle = at(fade, 1250);
        assertEquals(.707, middle.outgoing, .001);
        assertEquals(1, middle.incoming, 0);
        assertSame(Levels.INCOMING_ONLY, at(fade, 2500));
    }

    @Test public void punchyToSoftPreservesHardEnding() {
        SmartFadePlan plan = plan(0, 4000, 8000);
        assertEquals(3500, plan.overlapMs);
        Handoff fade = plan.begin();
        Levels opening = at(fade, 200);
        assertEquals(1, opening.incoming, 0);
        assertEquals(1, opening.outgoing, 0);
        assertEquals(1, at(fade, 3200).outgoing, 0);
        assertEquals(.707, at(fade, 3375).outgoing, .001);
        assertSame(Levels.INCOMING_ONLY, at(fade, 3500));
    }

    @Test public void punchyToPunchyWithSilenceOnly() {
        SmartFadePlan plan = new SmartFadePlan(edge(600, 0), edge(400, 0), 8000);
        assertEquals(400, plan.headStartMs);
        assertEquals(59400, plan.tailEndMs);
        assertEquals(20, plan.overlapMs);
        assertEquals(5L, plan.mixDelay(0, 1));
        assertEquals(3L, plan.mixDelay(10, 2));
        Levels middle = at(plan.begin(), 10);
        assertEquals(.707, middle.incoming, .001);
        assertEquals(.707, middle.outgoing, .001);
    }

    private static Edge pulses(int period, int phase, int length, boolean reverse) {
        float[] levels = new float[length];
        for (int i = 0; i < length; i++)
            levels[reverse ? length - i - 1 : i] = i % period == phase ? .4f : .12f;
        return new Edge(12000, levels, levels, null, 1);
    }

    @Test public void rhythmicBoundaryMatches18WithoutFadingUnrelatedTracks() {
        Edge tail = pulses(5, 1, 60, true);
        Edge head = pulses(5, 2, 60, false);
        SmartFadePlan aligned = new SmartFadePlan(tail, head, 4000);
        assertEquals(2100, aligned.overlapMs);
        assertEquals(0, aligned.headStartMs);
        Handoff mix = aligned.begin();
        at(mix, 0);
        Levels middle = at(mix, 1050);
        assertEquals(.7071, middle.outgoing, .001);
        assertEquals(.7071, middle.incoming, .001);
        assertEquals(1600, new SmartFadePlan(tail, head, 2000).overlapMs);
        assertEquals(0, new SmartFadePlan(tail, pulses(7, 2, 60, false), 4000).overlapMs);
        assertEquals(0, new SmartFadePlan(tail, pulses(5, 2, 20, false), 4000).overlapMs);
        float[] gap = bins(.12f);
        for (int i = 2; i < gap.length; i += 5) gap[i] = .4f;
        Arrays.fill(gap, 0, 3, 0f);
        SmartFadePlan splice = new SmartFadePlan(tail, new Edge(12000, gap, gap, null, 1), 4000);
        assertEquals(300, splice.headStartMs);
        assertEquals(20, splice.overlapMs);
        float[] irregular = bins(.12f);
        for (int i = 2; i < irregular.length; i += 5) if (i != 12) irregular[i] = .4f;
        assertEquals(0, new SmartFadePlan(tail, new Edge(12000, irregular, irregular, null, 1), 4000).overlapMs);
        assertEquals(0, new SmartFadePlan(tail, edge(0, 0), 4000).overlapMs);
    }

    @Test public void punchyToPunchyNoSilenceNoBeats() {
        assertEquals(0, plan(0, 0, 8000).overlapMs);
        assertEquals(0, plan(100, 100, 8000).overlapMs);
        assertEquals(0, new SmartFadePlan(edge(0, 0), edge(100, 0), 8000).overlapMs);
    }

    @Test public void localBinPeakAvoidsFalseHeadroomDip() {
        float[] peaks = bins(.98f);
        Arrays.fill(peaks, 0, 30, .1f);
        Edge tail = new Edge(60_000, bins(.02f), peaks, 0., 1);
        SmartFadePlan plan = new SmartFadePlan(tail, edge(0, 3000), 4000);
        assertEquals(1, at(plan.begin(), 1500).ceiling, 0);
    }

    @Test public void localBinPeakTrimsActualHotOverlap() {
        Limiter ceiling = new Limiter();
        double active = 2 * .707 * .95;
        assertEquals(.744, ceiling.apply(active, 15), .001);
        ceiling.apply(active, 30);
        double peak = ceiling.apply(active, 45);
        assertTrue(peak <= .78);
        double first = ceiling.apply(.2, 60);
        assertTrue(first > peak && first < .85);
        assertTrue(ceiling.apply(.2, 495) > .98);
        Edge hot = new Edge(60_000, bins(.02f), bins(.95f), 0., 1);
        assertEquals(1 / 1.9, at(new SmartFadePlan(hot, hot, 4000).begin(), 1000).ceiling, .001);
    }

    @Test public void zeroAndNegativeLengthNeverProducesNaN() {
        for (int overlap : new int[]{0, -1}) {
            Handoff fade = plan(400, 400, overlap).begin();
            assertSame(Levels.INCOMING_ONLY, fade.blend(-10, 0, 0, true, true, 1, 1));
        }
        Handoff fade = plan(400, 400, 400).begin();
        assertSame(Levels.INCOMING_ONLY, fade.blend(400, 0, 400, true, true, 1, 1));
        assertSame(Levels.INCOMING_ONLY, fade.blend(-10, 0, 410, true, true, 1, 1));
    }

    @Test public void monotonicProgressUnderClockJitter() {
        Handoff fade = plan(2000, 0, 2000).begin();
        Levels middle = at(fade, 1000);
        Levels jitter = fade.blend(850, 900, 1050, true, true, 1, 1);
        assertTrue(jitter.outgoing <= middle.outgoing);
        assertTrue(jitter.incoming >= middle.incoming);
        assertSame(Levels.INCOMING_ONLY, fade.blend(990, 990, 1501, true, true, 1, 1));
        assertSame(Levels.INCOMING_ONLY, at(fade, 1600));
    }

    @Test public void smartOverlapRespectsSettingShortSongsAndMeasuredWindows() {
        assertEquals(2000, plan(8000, 8000, 2000).overlapMs);
        Edge shortSong = new Edge(10_000, bins(.02f), bins(.1f), 0., 1);
        assertEquals(5000, new SmartFadePlan(shortSong, shortSong, 12000).overlapMs);
        assertEquals(3000, new SmartFadePlan(edge(5000, 3000), shortSong, 12000).overlapMs);
        Edge silent = new Edge(10_000, bins(0), bins(0), null, 1);
        assertTrue(silent.silenceMs < 2500);
        assertEquals(DEFAULT_LIMIT_MS, limit(3000));
    }

    @Test public void steadyQuietMusicAndLoudPulsesAreNotSilence() {
        for (float value : new float[]{.06f, .12f}) {
            float[] rms = bins(value);
            if (value == .12f) for (int i = 3; i < rms.length; i += 5) rms[i] = .4f;
            Edge steady = new Edge(60_000, rms, bins(.5f), null, 1);
            assertEquals(0, steady.silenceMs);
            assertEquals(0, steady.softMs);
        }
    }

    @Test public void lateIncomingDeckDoesNotFadeOutTheOnlyMovingDeck() {
        for (boolean incoming : new boolean[]{true, false}) {
            Handoff fade = plan(500, 500, 1000).begin();
            assertSame(Levels.OUTGOING_ONLY, at(fade, 0));
            assertSame(Levels.OUTGOING_ONLY, fade.blend(650, 0, 650, true, incoming, 1, 1));
            Levels middle = fade.blend(825, 175, 825, true, true, 1, 1);
            assertEquals(1, middle.incoming, 0);
            assertTrue(middle.outgoing > 0 && middle.outgoing < 1);
            assertEquals(middle.outgoing, fade.blend(950, 175, 950, true, incoming, 1, 1).outgoing, 0);
            assertSame(Levels.INCOMING_ONLY, fade.blend(1000, 175, 1000, true, true, 1, 1));
        }
    }

    @Test public void unavailableTailSetsFullLevelBeforeTheIncomingTrackResumes() {
        Handoff fade = plan(500, 500, 1000).begin();
        assertTrue(at(fade, 20).incoming < .5f);
        assertSame(Levels.INCOMING_ONLY, fade.blend(0, 0, 40, false, false, 1, 1));
        assertSame(Levels.INCOMING_ONLY, at(fade, 200));
    }

    @Test public void asymmetricEdgesProtectTheStrongSideEvenWhenTheIncomingPlayerIsLate() {
        for (int delay : new int[]{0, 100, 500, 1500}) {
            Handoff intro = plan(5000, 0, 5000).begin();
            Handoff ending = plan(0, 5000, 5000).begin();
            for (Handoff fade : new Handoff[]{intro, ending}) {
                fade.blend(delay, 0, delay, true, false, 1, 1);
                assertEquals(0, fade.blend(delay, 0, delay, true, true, 1, 1).incoming, 0);
            }
            assertEquals(1, intro.blend(delay + 100, 100, delay + 100, true, true, 1, 1).incoming, 0);
            assertEquals(1, ending.blend(3200, 3200 - delay, 3200, true, true, 1, 1).outgoing, 0);
            assertEquals(0, ending.blend(3500, 3500 - delay, 3500, true, true, 1, 1).outgoing, 0);
        }
    }

    @Test public void anIncomingStallNeverSilencesThePlayingTail() {
        Handoff fade = plan(2000, 2000, 4000).begin();
        Levels before = at(fade, 1000);
        Levels paused = fade.blend(1300, 1000, 1300, true, false, 1, 1);
        assertEquals(before.incoming, paused.incoming, 0);
        assertEquals(before.outgoing, paused.outgoing, 0);
        Levels resumed = fade.blend(2500, 1500, 2500, true, true, 1, 1);
        assertEquals(1, resumed.incoming, 0);
        assertEquals(1, resumed.outgoing, 0);
    }

    @Test public void aFrozenTailCannotHoldTheIncomingSongMutedOrReturnLater() {
        Handoff fade = plan(2000, 2000, 4000).begin();
        at(fade, 0);
        assertSame(Levels.OUTGOING_ONLY, fade.blend(0, 80, 80, true, true, 1, 1));
        assertSame(Levels.INCOMING_ONLY, fade.blend(0, 120, 120, true, true, 1, 1));
        assertSame(Levels.INCOMING_ONLY, at(fade, 250));
        Handoff stuck = plan(2000, 2000, 4000).begin();
        stuck.blend(0, 0, 200, true, false, 1, 1);
        assertSame(Levels.OUTGOING_ONLY, stuck.blend(0, 0, 600, true, false, 1, 1));
        assertSame(Levels.INCOMING_ONLY, stuck.blend(0, 0, 700, true, false, 1, 1));
    }

    @Test public void speedAndClockJitterDoNotChangeTheTaperOrExceedThePeakCeiling() {
        for (double speed : new double[]{.5, 1, 2}) {
            Edge tail = new Edge(60_000, bins(.02f), bins(.9f), 0., 1);
            Edge head = new Edge(60_000, bins(.02f), bins(.85f), 0., 1);
            Handoff fade = new SmartFadePlan(tail, head, 2000).begin();
            for (int time = 0; time <= 2000; time += 10) {
                Levels levels = fade.blend(time, time, (long) (time / speed), true, true, 1, 1);
                if (time == 1000) assertEquals(1, levels.incoming, 0);
                assertTrue((levels.outgoing * .9 + levels.incoming * .85) * levels.ceiling <= 1.000001);
            }
        }
    }
}
