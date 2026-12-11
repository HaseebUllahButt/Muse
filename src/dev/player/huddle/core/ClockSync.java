package dev.player.huddle.core;

/**
 * Finds the difference between this phone's clock and the host's clock.
 * Keeps recent round trips and trusts the fastest ones (Wi-Fi delay is uneven).
 */
public final class ClockSync {
    private static final int KEEP = 24;
    private final long[] offset = new long[KEEP], rtt = new long[KEEP];
    private int count, next;

    /** t0 = sent (local), t1 = host received, t2 = host sent, t3 = got reply (local). All ns. */
    public synchronized void add(long t0, long t1, long t2, long t3) {
        long r = (t3 - t0) - (t2 - t1);
        if (r < 0) return;
        offset[next] = ((t1 - t0) + (t2 - t3)) / 2;
        rtt[next] = r;
        next = (next + 1) % KEEP;
        if (count < KEEP) count++;
    }

    public synchronized int samples() { return count; }

    /** Host clock minus local clock in ns: average of the 3 fastest round trips. */
    public synchronized long offsetNs() {
        if (count == 0) return 0;
        Integer[] idx = new Integer[count];
        for (int i = 0; i < count; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> Long.compare(rtt[a], rtt[b]));
        int use = Math.min(3, count);
        long sum = 0;
        for (int i = 0; i < use; i++) sum += offset[idx[i]];
        return sum / use;
    }

    /** Fastest round trip seen, in ns. Half of it is the worst clock error. */
    public synchronized long bestRttNs() {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < count; i++) best = Math.min(best, rtt[i]);
        return count == 0 ? 0 : best;
    }
}
