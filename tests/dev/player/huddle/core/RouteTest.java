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
    private final LinkedBlockingQueue<Msg> offers = new LinkedBlockingQueue<>();
    private HostCore host;
    private HostCore.Member member;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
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
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    public void onState(String k, boolean playing, long pos, long at) {}
    public void onMembers(List<String> names, int self) {}
    public void onHotspot(GuestCore guest, Msg offer) { offers.add(offer); }
    public void onInternet(Msg offer) { offers.add(offer); }
    public void onFallback(GuestCore guest) { offers.add(new Msg("fallback")); }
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
        GuestCore guest = new GuestCore("Guest", 0, () -> pair(false), this);
        try {
            guest.connect("Guest", "listener", 0);
            check(joined.await(3, TimeUnit.SECONDS) && guest.slow() && guest.canRequestRoutes(), "Bluetooth control");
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
            check(host.members.size() == 1 && host.members.get(0) == member && member.lan, "Keep one listener");
        } finally {
            guest.leave();
            host.close();
        }
    }

    public static void main(String[] args) throws Exception {
        priority();
        new RouteTest().upgrades();
        System.out.println("Route order, reverse Direct negotiation, repeated upgrades and fallback passed");
    }
}
