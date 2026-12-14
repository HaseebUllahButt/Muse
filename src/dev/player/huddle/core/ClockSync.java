package dev.player.huddle.core;

/** Estimates host time from two-way probes without assuming equal delays in both directions. */
public final class ClockSync {
    private static final int KEEP = 32;
    private final long[] lower = new long[KEEP], upper = new long[KEEP], received = new long[KEEP];
    private int count, next;
    private long cutoff = Long.MIN_VALUE;
    private long nextSummary;
    private long offset, uncertainty, best;

    /** Replies sent before the network change must not seed the new clock. */
    public synchronized void reset(long now) {
        cutoff = now;
        count = next = 0;
        offset = uncertainty = best = 0;
    }

    /** t0 = local send, t1 = host receive, t2 = host send, t3 = local receive. All ns. */
    public synchronized void add(long t0, long t1, long t2, long t3) {
        if (t0 < cutoff || t3 < t0 || t2 < t1 || t3 - t0 < t2 - t1) return;
        // The offset cannot exceed t1-t0 or be less than t2-t3. The fastest
        // outbound and inbound packets need not be part of the same exchange.
        long lo = t2 - t3, hi = t1 - t0;
        if (lo > hi) return;
        lower[next] = lo;
        upper[next] = hi;
        received[next] = t3;
        next = (next + 1) % KEEP;
        if (count < KEEP) count++;

        best = hi - lo;
        for (int i = 0; i < count; i++) {
            // Allow the clocks to drift apart by 100 microseconds per second.
            long drift = Math.max(0, t3 - received[i]) / 10000;
            lo = Math.max(lo, lower[i] - drift);
            hi = Math.min(hi, upper[i] + drift);
            best = Math.min(best, upper[i] - lower[i]);
        }
        if (lo > hi) {
            // One phone's monotonic clock can stop during sleep.
            reset(t0);
            lower[0] = lo = t2 - t3;
            upper[0] = hi = t1 - t0;
            received[0] = t3;
            best = hi - lo;
            count = next = 1;
        }
        uncertainty = (hi - lo) / 2;
        offset = lo + uncertainty;
        if (ready() && t3 >= nextSummary) {
            nextSummary = t3 + 10_000_000_000L;
            Diag.log("clock", "host offset us=" + offset / 1000 + " uncertainty us=" + uncertainty / 1000
                    + " best round trip us=" + best / 1000);
        }
    }

    public synchronized int samples() { return count; }
    public synchronized long offsetNs() { return offset; }
    /** Long internet round trips can leave a wide clock bound even when playback tracks the host. */
    public synchronized String playbackStatus(boolean internet, int readings, boolean aligned) {
        if (!ready()) return "checking";
        if (uncertainty <= 15_000_000L) return aligned ? "sync" : "catch";
        if (!internet || readings < 3) return "checking";
        return aligned ? "together" : "catch";
    }

    public synchronized long bestRttNs() { return best; }
    public synchronized long uncertaintyNs() { return uncertainty; }
    public synchronized boolean ready() {
        return count >= 3 && (uncertainty <= 12_000_000L || count >= 12);
    }
}
