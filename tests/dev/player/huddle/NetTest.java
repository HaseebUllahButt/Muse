package dev.player.huddle;

import java.net.InetAddress;

public final class NetTest {
    public static void main(String[] args) throws Exception {
        InetAddress a = ip("192.168.43.1"), b = ip("192.168.43.200"), c = ip("192.168.44.1");
        check(Net.samePrefix(a, b, 24));
        check(!Net.samePrefix(a, c, 24));
        check(Net.samePrefix(a, c, 21));
        check(!Net.samePrefix(a, c, 22));
        check(Net.samePrefix(ip("10.0.0.130"), ip("10.0.0.190"), 26));
        check(!Net.samePrefix(ip("10.0.0.130"), ip("10.0.0.10"), 26));
        check(Net.samePrefix(a, c, 0));
        check(!Net.samePrefix(a, ip("fe80::1"), 24));
        check(!Net.samePrefix(a, b, 33));
        check(!Net.samePrefix(a, null, 24));
        check(a.equals(Net.numeric("192.168.43.1")));
        check(ip("fe80::1").equals(Net.numeric("fe80::1")));
        for (String bad : new String[]{null, "", "localhost", "192.168.1", "999.0.0.1", "127.0.0.1.invalid", "192.168.00.2"})
            check(Net.numeric(bad) == null);
        System.out.println("NetTest ok");
    }

    private static InetAddress ip(String s) throws Exception { return InetAddress.getByName(s); }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
