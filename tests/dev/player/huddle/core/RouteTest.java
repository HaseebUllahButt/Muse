package dev.player.huddle.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static dev.player.huddle.core.RouteRace.Path.*;

/** Real encrypted sockets with simulated radio properties. */
public final class RouteTest implements HostCore.Events, GuestCore.Events {
    private final CountDownLatch joined = new CountDownLatch(1);
    private final CountDownLatch wifiVolume = new CountDownLatch(1);
    private final RoomVolume level = new RoomVolume(6, 15, -23.5f);
    private final LinkedBlockingQueue<Msg> offers = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<String> tracks = new LinkedBlockingQueue<>();
    private HostCore host;
    private HostCore.Member member;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void directChannels() {
        for (int wifi : new int[]{2412, 2437, 2472, 5180, 5240, 5745, 5825})
            check(DirectChannel.preferred(wifi) == wifi, "Use shared channel " + wifi);
        for (int wifi : new int[]{-1, 0, 2484, 5260, 5500, 5746, 5955})
            check(DirectChannel.preferred(wifi) == 0, "Use fallback for " + wifi);
        int five = DirectChannel.BAND_5, two = DirectChannel.BAND_2, auto = DirectChannel.AUTO;
        plan(5180, true, 5180, two, auto);
        plan(2437, true, 2437, auto);
        plan(-1, true, five, two, auto);
        plan(-1, false, two, auto);
        plan(5500, true, two, auto);
        plan(0, true, two, auto);
        check(DirectChannel.canPause(5745, 2437, true, true), "Idle group on another channel");
        check(!DirectChannel.canPause(5745, 5745, true, true), "Same channel");
        check(!DirectChannel.canPause(5745, 2437, false, true), "Possible Direct listener");
        check(!DirectChannel.canPause(5745, 2437, true, false), "Android reports a client");
        check(!DirectChannel.canPause(0, 2437, true, true), "Unknown Wi-Fi channel");
        check(!DirectChannel.canPause(5745, 0, true, true), "Unknown Direct channel");
    }

    private static void plan(int wifi, boolean fiveGhz, int... expected) {
        check(java.util.Arrays.equals(DirectChannel.plan(wifi, fiveGhz), expected), "Group order for " + wifi + " " + fiveGhz);
    }

    private static void priority() {
        List<String> order = new ArrayList<>();
        List<Runnable> fail = new ArrayList<>();
        RouteRace race = new RouteRace(3, () -> order.add("fallback"));
        race.result(INTERNET, next -> { order.add("internet"); fail.add(next); });
        race.result(DIRECT, next -> { order.add("direct"); fail.add(next); });
        check(order.isEmpty(), "Give shared Wi-Fi a chance");
        race.result(LAN, next -> { order.add("lan"); fail.add(next); });
        race.expire();
        check(order.equals(List.of("lan")), "Do not interrupt a join with a timeout");
        fail.get(0).run();
        fail.get(1).run();
        fail.get(2).run();
        check(order.equals(List.of("lan", "direct", "internet", "fallback")), "Route order");

        order.clear();
        RouteRace slow = new RouteRace(2, () -> order.add("fallback"));
        slow.result(INTERNET, next -> order.add("internet"));
        slow.endGrace();
        slow.close();
        slow.result(DIRECT, next -> order.add("direct"));
        slow.expire();
        check(order.equals(List.of("internet")), "A slow radio must not block or duplicate a join");

        RouteRace silent = new RouteRace(1, () -> order.add("fallback"));
        silent.expire();
        silent.result(DIRECT, next -> order.add("direct"));
        check(order.equals(List.of("internet", "fallback")), "Ignore late results after timeout");
    }

    private record Radio(Link link, boolean internet) implements Link {
        public boolean slow() { return !internet; }
        public String peer() { return link.peer(); }
        public InputStream input() throws IOException { return link.input(); }
        public OutputStream output() throws IOException { return link.output(); }
        public void close() { link.close(); }
    }

    private Link pair(boolean internet) throws IOException {
        try (ServerSocket listener = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            Socket client = new Socket(listener.getInetAddress(), listener.getLocalPort());
            host.acceptLink(new Radio(new Link.Tcp(listener.accept()), internet));
            return new Radio(new Link.Tcp(client), internet);
        }
    }

    public void onJoinRequest(HostCore.Member m) { member = m; host.allow(m); }
    public void onMembersChanged() {}
    public void onCommand(HostCore.Member m, String cmd, int arg) {}
    public void onOffer(HostCore.Member m, TrackInfo t) {}
    public void onWaiting(int code) {}
    public void onJoined(String room) { joined.countDown(); }
    public void onLeft(String why) {}
    public void onTrack(TrackInfo t) { if (t != null) tracks.add(t.key); }
    public void onNext(TrackInfo t) {}
    public void onState(String k, boolean playing, long pos, long at) {}
    public void onMembers(List<String> names, int self) {}
    public void onVolumeGroups(List<VolumeGroups.Group> groups) {
        if (member.lan && groups.size() == 1 && groups.get(0).level().equals(level)) wifiVolume.countDown();
    }
    public void onHotspot(GuestCore guest, Msg offer) { offers.add(offer); }
    public void onInternet(Msg offer) { offers.add(offer); }
    public void onFallback(GuestCore guest) { offers.add(new Msg("fallback")); }
    public void onResync() { offers.add(new Msg("retry")); }
    public void onRoutes(HostCore.Member m, int attempt) { host.offerRoutes(m, "127.0.0.1", attempt); }
    public void onReverseDirect(HostCore.Member m, Msg offer) {
        if (offer.integer("freq") == 2452) m.reverseAddress("127.0.0.1", host.port(), offer.integer("attempt"));
    }

    private Msg reply() throws InterruptedException {
        Msg msg = offers.poll(3, TimeUnit.SECONDS);
        check(msg != null, "Missing route response");
        return msg;
    }

    private void upgrades() throws Exception {
        host = new HostCore("Host", "session", (k, w) -> null, this);
        host.volumes.add("Main", level);
        GuestCore guest = new GuestCore("Guest", 0, () -> pair(false), this);
        try {
            guest.connect("Guest", "listener", 0);
            check(joined.await(3, TimeUnit.SECONDS) && guest.slow() && guest.canRequestRoutes(), "Bluetooth control");
            int loopback = 0x0100007f;
            check(!DirectChannel.sharedOnly(DirectChannel.listeners(host), loopback), "Keep Direct for Bluetooth");
            member.offerInternet("test", "test", 1);
            check(guest.upgrade(() -> pair(true), reply().str("ticket")) && guest.internet(), "Internet upgrade");
            host.setDirect("DIRECT-hd-abcd", "abcdefghijkl", 2462);
            guest.requestRoutes(2);
            Msg paths = reply();
            check(paths.integer("attempt") == 2 && paths.bool("direct") && paths.has("lan"), "Private routes");
            guest.offerDirect("DIRECT-hd-efgh", "abcdefghijkl", 2452, 3);
            Msg reverse = reply();
            check(reverse.integer("attempt") == 3 && reverse.bool("reverse"), "Reverse Direct");
            Link.Dialer local = Link.Tcp.to("127.0.0.1", host.port(), 1000);
            check(!guest.upgrade(local, paths.str("ticket")), "Reject obsolete route");
            check(guest.upgrade(local, reverse.str("ticket")) && !guest.internet(), "Direct upgrade");
            guest.hotspotLost();
            check(reply().type.equals("fallback") && guest.internet(), "Restore working internet");
            guest.requestRoutes(4);
            check(guest.upgrade(local, reply().str("ticket"), true), "Promote to shared Wi-Fi");
            // The upgrade reply arrives before the host switches links and sends the room settings.
            check(wifiVolume.await(3, TimeUnit.SECONDS), "Shared volume after Wi-Fi upgrade");
            check(host.members.size() == 1 && host.members.get(0) == member && member.lan, "Keep one listener");
            List<Link> links = DirectChannel.listeners(host);
            check(DirectChannel.sharedOnly(links, loopback), "Match the local socket to Wi-Fi");
            check(!DirectChannel.sharedOnly(links, 0x0101a8c0), "Keep Direct for a different local address");
            check(!DirectChannel.sharedOnly(links, 0), "Unknown local address");
            check(!DirectChannel.sharedOnly(List.of(), loopback), "Keep Direct for the first listener");
        } finally {
            guest.leave();
            host.close();
        }
    }

    private void hostFallsBackFirst() throws Exception {
        host = new HostCore("Host", "first", (k, w) -> null, this);
        GuestCore guest = new GuestCore("Guest", 0, () -> pair(false), this);
        try {
            guest.connect("Guest", "listener", 0);
            check(joined.await(3, TimeUnit.SECONDS), "Initial link");
            member.offerInternet("test", "test", 1);
            String ticket = reply().str("ticket");
            Conn fresh = new Conn(pair(true), false);
            try {
                fresh.sendNow(new Msg("upgrade").put("ticket", ticket));
                check("upgraded".equals(fresh.readOne().type), "Host accepted the new link");
                // The host detects the drop first. A guest still on the new link
                // ignores the song sent over the backup until it too switches.
                check("track".equals(fresh.readOne().type), "Host switched to the new link");
                member.conn.close();
                host.setTrack(new TrackInfo("new", "Song", "", "", "opus", 1000, 123, false));
                host.resync();
                check(reply().type.equals("retry") && "new".equals(tracks.poll()), "Early backup update");
                host.onMsg(member.conn, new Msg("fallback").put("ticket", ticket));
                host.resync();
                check(reply().type.equals("retry") && "new".equals(tracks.poll()), "Lost song during fallback");
            } finally { fresh.close(); }
        } finally {
            guest.leave();
            host.close();
        }
    }

    private void moveSong() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("muse-upgrade");
        var song = dir.resolve("source.opus");
        var dest = dir.resolve("copy.opus");
        byte[] data = new byte[182000];
        new java.util.Random(17).nextBytes(data);
        System.arraycopy("OggS".getBytes(), 0, data, 0, 4);
        data[4] = 0;
        data[26] = 1;
        data[27] = 19;
        System.arraycopy("OpusHead".getBytes(), 0, data, 28, 8);
        java.nio.file.Files.write(song, data);
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        host = new HostCore("Host", "switch", (k, w) -> song.toFile(), this);
        GuestCore guest = new GuestCore("Guest", 0, () -> pair(false), this);
        try {
            guest.connect("Guest", "listener", 0);
            check(joined.await(3, TimeUnit.SECONDS) && guest.slow(), "Start on Bluetooth");
            host.retrySlowMembers();
            check(reply().type.equals("retry"), "Host can ask a Bluetooth listener to retry");
            var download = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                guest.fetch("song", OpusFile.NORMAL, dest.toFile(), (done, total) -> {
                    started.countDown();
                    try { resume.await(4, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }));
            check(started.await(3, TimeUnit.SECONDS), "Bluetooth file started");
            var attempts = new java.util.concurrent.atomic.AtomicInteger();
            Link.Dialer wifi = new Link.Dialer() {
                public Link dial() throws IOException {
                    return Link.Tcp.to("127.0.0.1", host.port(), 1000).dial();
                }
                public Link transfer() throws IOException {
                    if (attempts.incrementAndGet() == 1) throw new java.net.SocketException("Connection reset");
                    return dial();
                }
            };
            guest.requestRoutes(1);
            check(guest.upgrade(wifi, reply().str("ticket")), "Upgrade during Bluetooth transfer");
            resume.countDown();
            check(!download.get(3, TimeUnit.SECONDS) && !dest.toFile().exists(), "Discard old copy");
            host.retrySlowMembers();
            int active = guest.route();
            check(!guest.restoreStandby(active - 1), "Ignore a previous route's timeout");
            check(guest.restoreStandby(active), "Act on the current route's timeout");
            check(!guest.restoreStandby(active), "Act only once");
            check(reply().type.equals("fallback") && guest.slow(), "Keep Bluetooth available");
            check(!guest.upgrade(() -> { throw new AssertionError("Stale dial"); }, "", false, active),
                    "Skip an old upgrade after fallback");
            guest.requestRoutes(2);
            String ticket = reply().str("ticket");
            var current = new java.util.concurrent.atomic.AtomicBoolean(true);
            check(!guest.upgrade(() -> {
                current.set(false);
                return wifi.dial();
            }, ticket, false, guest.route(), current::get) && guest.slow(), "Skip a late connection after a song change");
            check(guest.upgrade(wifi, ticket), "Retry Wi-Fi after fallback");
            check(guest.fetch("song", OpusFile.NORMAL, dest.toFile(), null), "Recover reset song connection");
            check(attempts.get() == 2 && java.nio.file.Files.mismatch(song, dest) == -1, "One intact song");
            check(host.members.size() == 1, "No duplicate listeners");
        } finally {
            resume.countDown();
            guest.leave();
            host.close();
            java.nio.file.Files.deleteIfExists(dest);
            java.nio.file.Files.delete(song);
            java.nio.file.Files.delete(dir);
        }
    }

    /** A guest on a poor router moves to Direct, keeps the router link as backup, and can return to it. */
    private void leaveSharedWifi() throws Exception {
        host = new HostCore("Host", "router", (k, w) -> null, this);
        GuestCore guest = new GuestCore("127.0.0.1", host.port(), this);
        try {
            guest.connect("Guest", "listener", 0);
            check(joined.await(3, TimeUnit.SECONDS) && !guest.slow() && !guest.internet(), "Join over shared Wi-Fi");
            host.setDirect("DIRECT-hd-abcd", "abcdefghijkl", 2462);
            guest.requestRoutes(1);
            check(offers.poll(400, TimeUnit.MILLISECONDS) == null && !member.canImprove(), "Healthy Wi-Fi stays");
            guest.requestRoutes(2, true);
            Msg paths = reply();
            check(paths.integer("attempt") == 2 && paths.bool("direct"), "Offer Direct to a poor link");
            Link.Dialer direct = Link.Tcp.to("127.0.0.1", host.port(), 1000);
            check(guest.upgrade(direct, paths.str("ticket")) && guest.usingHotspot(), "Switch to Direct");
            // The host confirms before it swaps its own links.
            for (int i = 0; i < 60 && !member.hotspot; i++) Thread.sleep(20);
            check(member.hotspot && !member.canImprove() && host.members.size() == 1, "One listener on Direct");
            guest.hotspotLost();
            check(reply().type.equals("fallback") && !guest.usingHotspot() && !guest.slow(), "Back to shared Wi-Fi");
            for (int i = 0; i < 60 && member.hotspot; i++) Thread.sleep(20);
            check(!member.hotspot && host.members.size() == 1, "Keep the listener");
        } finally {
            guest.leave();
            host.close();
        }
    }

    public static void main(String[] args) throws Exception {
        directChannels();
        priority();
        new RouteTest().upgrades();
        new RouteTest().hostFallsBackFirst();
        new RouteTest().leaveSharedWifi();
        new RouteTest().moveSong();
        System.out.println("Bluetooth song cancellation, Wi-Fi retry and exact file comparison passed");
        System.out.println("Route order, reverse Direct negotiation, repeated upgrades and fallback passed");
    }
}
