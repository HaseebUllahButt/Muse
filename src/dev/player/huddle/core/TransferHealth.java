package dev.player.huddle.core;

/** One audio request. All times are monotonic milliseconds. */
public final class TransferHealth {
    private long start, base, last, bytes, size;
    private boolean complete;

    public TransferHealth(long now) { start = now; }

    public void progress(long now, long done, long total) {
        // Exclude encoder preparation and any bytes discarded by a full retry.
        if (bytes == 0 || done < bytes) {
            start = now;
            base = done;
        }
        last = now;
        bytes = done;
        size = total;
        complete = done == total;
    }

    public boolean finishing(long now) {
        if (complete) return true;
        if (bytes == 0 || now - last >= 8000) return false;
        // A stream can outgrow its estimate. It then advertises one extra byte.
        long left = size - bytes;
        long elapsed = now - start;
        long rate = elapsed < 2000 ? 0 : (bytes - base) * 1000 / elapsed;
        return left > 1 && left <= Math.max(128 * 1024, rate * 6);
    }

    public boolean poor(long now, boolean delayed) {
        if (complete) return false;
        if (bytes == 0) return delayed && now - start >= 10000;
        if (now - last >= 8000) return true;
        long elapsed = now - start;
        if (elapsed < 8000) return false;
        long rate = (bytes - base) * 1000 / elapsed;
        boolean slow = rate < (delayed ? 96 : 32) * 1024 && !finishing(now);
        start = now;
        base = bytes;
        return slow;
    }

    /** Per-room cooldowns. A failed path must not immediately win another probe. */
    public static final class Routes {
        private long lan, direct, internet, next;
        private boolean provenDirect;

        public void directWorked() { provenDirect = true; }
        public boolean preferDirect(long now) {
            return provenDirect && !allowInternet(now) && allowDirect(now);
        }
        public boolean allowLan(long now) { return now >= lan; }
        public boolean allowDirect(long now) { return now >= direct; }
        public boolean allowInternet(long now) { return now >= internet; }
        public boolean canRecover(long now) { return now >= next; }

        public void failed(long now, boolean shared, boolean nearby) {
            if (shared) lan = now + 90000;
            else if (nearby) direct = now + 45000;
            else internet = now + 90000;
            next = now + 15000;
        }
    }
}
