package dev.player.huddle;

import java.net.InetAddress;

/** Address checks that work on every Android version. */
final class Net {
    private Net() {}

    /** True if both addresses are the same type and share their first {@code prefix} bits. */
    static boolean samePrefix(InetAddress a, InetAddress b, int prefix) {
        if (a == null || b == null) return false;
        byte[] x = a.getAddress(), y = b.getAddress();
        if (x.length != y.length || prefix < 0 || prefix > x.length * 8) return false;
        int whole = prefix / 8, rest = prefix % 8;
        for (int i = 0; i < whole; i++) if (x[i] != y[i]) return false;
        if (rest == 0) return true;
        int mask = 0xff << (8 - rest) & 0xff;
        return (x[whole] & mask) == (y[whole] & mask);
    }
}
