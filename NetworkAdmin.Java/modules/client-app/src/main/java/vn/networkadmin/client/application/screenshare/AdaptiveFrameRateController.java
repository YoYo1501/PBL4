package vn.networkadmin.client.application.screenshare;

import java.util.concurrent.TimeUnit;

/** Adjusts capture rate using sender pressure, not an assumed measured link capacity. */
final class AdaptiveFrameRateController {
    static final int MAX_FPS = 12;
    static final int POLL_DELAY_MS = 33;
    private static final int[] FPS_LEVELS = {6, 8, 10, MAX_FPS};
    private static final int SLOW_SAMPLES = 3;
    private static final int FAST_SAMPLES = 8;
    private int level = FPS_LEVELS.length - 1;
    private int slowCount;
    private int fastCount;

    int fps() { return FPS_LEVELS[level]; }

    /** Call only for transmitted frames; static screens give no network feedback. */
    int observe(long processingNanos, long skippedCaptures) {
        long cycleNanos = Math.max(0, processingNanos) + TimeUnit.MILLISECONDS.toNanos(POLL_DELAY_MS);
        long budget = TimeUnit.SECONDS.toNanos(1) / fps();

        if (skippedCaptures > 0 || cycleNanos >= budget) {
            fastCount = 0;
            if (++slowCount >= SLOW_SAMPLES) {
                slowCount = 0;
                if (level > 0) level--;
            }
        } else {
            slowCount = 0;
            // Increase only when there is headroom at the next higher rate.
            long nextBudget = level < FPS_LEVELS.length - 1
                    ? TimeUnit.SECONDS.toNanos(1) / FPS_LEVELS[level + 1] : 0;
            if (nextBudget > 0 && cycleNanos <= nextBudget * 4 / 5) {
                if (++fastCount >= FAST_SAMPLES) {
                    fastCount = 0;
                    level++;
                }
            } else {
                fastCount = 0;
            }
        }
        return fps();
    }
}
