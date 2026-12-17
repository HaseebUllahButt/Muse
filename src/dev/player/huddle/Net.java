package dev.player.huddle;

import java.net.InetAddress;

/** Address checks that work on every Android version. */
final class Net {
    private Net() {}

    /** Parse numeric addresses without resolving a remote host name. */
    static InetAddress numeric(String ip) {
        if (ip == null || ip.length() > 64) return null;
        try {
            if (ip.indexOf(':') >= 0 && ip.matches("[0-9a-fA-F:.]+(%[0-9]+)?"))
                return InetAddress.getByName(ip);
            String[] parts = ip.split("[.]", -1);
            if (parts.length != 4) return null;
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return null;
                int n = Integer.parseInt(parts[i]);
                if (n > 255) return null;
                bytes[i] = (byte) n;
            }
            return InetAddress.getByAddress(bytes);
        } catch (java.net.UnknownHostException e) { return null; }
    }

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
