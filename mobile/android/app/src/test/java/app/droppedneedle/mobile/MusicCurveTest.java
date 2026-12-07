package app.droppedneedle.mobile;
import org.junit.Test;
import static org.junit.Assert.*;

public final class MusicCurveTest {
    @Test public void combinesWithoutBoostAndResamplesForTheActiveHardware() {
        int[] centers = {31000, 62000, 125000, 250000, 500000, 16000000};
        int[] output = {-200, 0, -800, -1200, -1100, 0};
        int[] music = {800,600,400,200,0,0,0,0,0,0};
        assertArrayEquals(new int[]{0,0,-1000,-1200,-1200,-600}, MusicCurve.mix(centers, output, true, music,-1200,1200));
        assertArrayEquals(output, MusicCurve.mix(centers, output, true, null,-1200,1200));
        assertArrayEquals(new int[]{500,500,400,200,0,0}, MusicCurve.mix(centers, output, false, music,-400,500));
        assertArrayEquals(new int[]{300}, MusicCurve.mix(new int[]{176777},new int[]{0},false,music,-400,500));
    }
}
