package vn.networkadmin.client.application.screenshare;

import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveFrameRateControllerTest {
    private static long ms(int value) { return TimeUnit.MILLISECONDS.toNanos(value); }

    @Test void decreasesGraduallyAndNeverBelowSix() {
        var rate = new AdaptiveFrameRateController();
        assertEquals(12, rate.fps());
        assertEquals(12, rate.observe(ms(150), 0));
        assertEquals(12, rate.observe(ms(150), 0));
        assertEquals(10, rate.observe(ms(150), 0));
        for (int i = 0; i < 30; i++) rate.observe(ms(150), 0);
        assertEquals(6, rate.fps());
    }

    @Test void recoversOnlyAfterSustainedHeadroomAndNeverAboveTwelve() {
        var rate = new AdaptiveFrameRateController();
        for (int i = 0; i < 9; i++) rate.observe(ms(150), 0);
        assertEquals(6, rate.fps());
        for (int i = 0; i < 7; i++) assertEquals(6, rate.observe(ms(2), 0));
        assertEquals(8, rate.observe(ms(2), 0));
        for (int i = 0; i < 30; i++) rate.observe(ms(2), 0);
        assertEquals(12, rate.fps());
    }

    @Test void doesNotDropAfterOneTransientSlowSampleButDetectsSkippedCaptures() {
        var rate = new AdaptiveFrameRateController();
        for (int i = 0; i < 5; i++) {
            rate.observe(ms(150), 0);
            assertEquals(12, rate.observe(ms(2), 0));
        }
        for (int i = 0; i < 3; i++) rate.observe(ms(2), 1);
        assertEquals(10, rate.fps());
    }

    @Test void doesNotIncreaseWithoutHeadroomAtNextRate() {
        var rate = new AdaptiveFrameRateController();
        for (int i = 0; i < 3; i++) rate.observe(ms(150), 0);
        assertEquals(10, rate.fps());
        // 45 ms send/encode + 33 ms polling = 78 ms, not enough margin at 12 FPS.
        for (int i = 0; i < 20; i++) rate.observe(ms(45), 0);
        assertEquals(10, rate.fps());
    }
}
