package com.dewitt.cassidyspeed;

/**
 * Display-only rolling average for the live rate displays (v1.8).
 *
 * Why: the raw per-second TrafficStats delta is an instantaneous
 * burst reading. A single busy second can spike to ~800 Mbps on a
 * link whose sustained speed — the number Ookla reports, and the
 * number Chris compares against — is ~500–600 Mbps, which made the
 * live needle look like it was lying. The live displays (main-screen
 * readout, the persistent notification, and the needle shown while
 * a test runs) now paint the mean of the last few samples instead:
 * same underlying sampling, steadier needle, sustained-speed feel.
 *
 * This is strictly a display filter. The speed TEST's result math
 * (total bytes over the steady-state window ÷ window seconds) does
 * not pass through here and is unchanged.
 *
 * Not thread-safe by design: every caller runs on the main looper
 * (MainActivity's sampler and test callbacks are posted to the UI
 * thread; SpeedService's Handler is on the main looper too).
 */
public final class RateSmoother {

    private final double[] ring;
    private int count;
    private int head;
    private double sum;

    /** @param window how many recent samples to average (e.g. 3 ≈ last ~3 s at 1 s cadence). */
    public RateSmoother(int window) {
        ring = new double[Math.max(1, window)];
    }

    /** Feed one sample; returns the mean of the samples currently in the window. */
    public double add(double value) {
        if (count == ring.length) {
            sum -= ring[head];
        } else {
            count++;
        }
        ring[head] = value;
        sum += value;
        head = (head + 1) % ring.length;
        return current();
    }

    /** The current window mean (0 before the first sample). */
    public double current() {
        return count == 0 ? 0 : sum / count;
    }

    /** Forget all samples — used when the byte baselines reset, so a restart never paints a stale spike. */
    public void reset() {
        count = 0;
        head = 0;
        sum = 0;
    }
}
