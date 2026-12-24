package dev.player.huddle.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Channel choices for a Huddle hosted on this phone. */
public final class DirectChannel {
    private DirectChannel() {}

    // Use the common 5 GHz channels outside radar ranges. Let Android reject
    // channels the local radio cannot host. Zero selects the 2.4 GHz fallback.
    public static int preferred(int wifi) {
        if (wifi >= 2412 && wifi <= 2472 && (wifi - 2412) % 5 == 0) return wifi;
        if (wifi >= 5180 && wifi <= 5240 && (wifi - 5180) % 20 == 0) return wifi;
        if (wifi >= 5745 && wifi <= 5825 && (wifi - 5745) % 20 == 0) return wifi;
        return 0;
    }

    public static final int AUTO = 0, BAND_2 = 2, BAND_5 = 5;

    /** Group requests in order: a channel in MHz, or one of the bands above.
     * A router channel comes first, so one radio can serve both networks. Without a router,
     * 5 GHz is faster and leaves 2.4 GHz to Bluetooth headphones. wifi is -1 without a router. */
    public static int[] plan(int wifi, boolean fiveGhz) {
        int shared = preferred(wifi);
        if (shared >= 5000) return new int[]{shared, BAND_2, AUTO};
        if (shared > 0) return new int[]{shared, AUTO};
        if (wifi < 0 && fiveGhz) return new int[]{BAND_5, BAND_2, AUTO};
        return new int[]{BAND_2, AUTO};
    }

    // Playback updates also report membership. Only actual connection changes
    // should restart the time reserved for a new join.
    public static List<Link> listeners(HostCore host) {
        if (host == null || !host.waiting.isEmpty() || !host.reconnecting().isEmpty())
            return Collections.emptyList();
        List<Link> links = new ArrayList<>();
        for (HostCore.Member member : host.members) links.add(member.conn.link);
        return links;
    }

    // Android reports the phone's Wi-Fi IPv4 address in little-endian order.
    // Direct may use a subnet other than 192.168.49, so compare local addresses.
    public static boolean sharedOnly(List<Link> links, int wifiIp) {
        if (wifiIp == 0 || links.isEmpty()) return false;
        byte[] address = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(wifiIp).array();
        for (Link link : links) {
            if (!(link instanceof Link.Tcp tcp) || tcp.socket.isClosed()
                    || !java.util.Arrays.equals(address, tcp.socket.getLocalAddress().getAddress())) return false;
        }
        return true;
    }

    public static boolean different(int wifi, int group) {
        return wifi > 0 && group > 0 && wifi != group;
    }

    public static boolean canPause(int wifi, int group, boolean sharedOnly, boolean empty) {
        return different(wifi, group) && sharedOnly && empty;
    }
}
