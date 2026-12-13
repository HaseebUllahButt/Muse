package dev.player.huddle;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.TrackInfo;
import java.io.File;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real encrypted links on loopback. No Android device, discovery or fixed port required. */
public final class ReconnectTest implements HostCore.Events, GuestCore.Events {
    private final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private HostCore accepting;

    public void onJoinRequest(HostCore.Member m) { accepting.allow(m); }
    public void onMembersChanged() {}
    public void onCommand(HostCore.Member m, String cmd, int arg) {}
    public void onOffer(HostCore.Member m, TrackInfo t) {}
    public void onWaiting(int code) {}
    public void onJoined(String room) { messages.add("joined"); }
    public void onLeft(String why) { messages.add(why); }
    public void onDirect(String ssid, String pass, int freq) { messages.add("direct " + freq); }
    public void onState(String key, boolean play, long pos, long at) { messages.add(key + " " + play + " " + pos); }
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    public void onMembers(List<String> names) {}

    private void expect(String result) throws Exception {
        String actual = messages.poll(3, TimeUnit.SECONDS);
        if (!result.equals(actual)) throw new AssertionError("Expected " + result + ", got " + actual);
    }

    private GuestCore connect(HostCore host, GuestCore.Session session) throws Exception {
        accepting = host;
        GuestCore g = new GuestCore("127.0.0.1", host.port(), this);
        g.connect("Guest", "guest-id", 0, 1500, session);
        return g;
    }

    private void run() throws Exception {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1);
        HostCore host = new HostCore("Host", "original", (k, w) -> {
            reading.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return null;
        }, this);
        HostCore other = new HostCore("Host", "other", (k, w) -> null, this);
        HostCore restarted = new HostCore("Host", "original", (k, w) -> null, this);
        try {
            host.setBluetoothPort(131);
            GuestCore guest = connect(host, null);
            expect("joined");
            host.setDirect("DIRECT-hd-test", "test-only", 2412);
            expect("direct 2412");
            GuestCore.Session session = guest.session();
            if (session.bluetoothPort != 131) throw new AssertionError("Wrong backup channel");
            GuestCore first = guest;
            File target = File.createTempFile("huddle-recovery", ".part");
            try {
                CompletableFuture<Boolean> download = CompletableFuture.supplyAsync(
                        () -> first.fetch("song", "file", target, null));
                if (!reading.await(3, TimeUnit.SECONDS)) throw new AssertionError("No transfer");
                host.members.get(0).conn.close();
                expect("lost");
                if (download.get(2, TimeUnit.SECONDS)) throw new AssertionError("Accepted an incomplete song");
            } finally {
                release.countDown();
                target.delete();
            }
            connect(other, session);
            expect("lost");
            if (!other.members.isEmpty()) throw new AssertionError("Joined a different room");
            connect(restarted, session);
            expect("lost");
            for (int i = 0; i < 4; i++) {
                host.sendState("song", i % 2 == 0, i, 1);
                guest = connect(host, session);
                expect("joined");
                expect("direct 2412");
                expect("song " + (i % 2 == 0) + " " + i);
                if (host.members.size() != 1) throw new AssertionError("Duplicate guest");
                if (i < 3) {
                    host.members.get(0).conn.close();
                    expect("lost");
                }
            }
            String event = host.group().event;
            String group = host.group().key;
            host.setHidden(true);
            connect(host, null);
            expect("hidden");
            if (host.members.size() != 1 || !host.waiting.isEmpty()) throw new AssertionError("Hidden join");
            session = guest.session();
            host.members.get(0).conn.close();
            expect("lost");
            guest = connect(host, session);
            expect("joined");
            expect("direct 2412");
            expect("song false 3");
            if (!event.equals(host.group().event) || !group.equals(host.group().key))
                throw new AssertionError("Reconnect changed the folder");
            session = guest.session();
            host.kick(host.members.get(0));
            expect("removed");
            connect(host, session);
            expect("hidden");
            host.setHidden(false);
            connect(host, null);
            expect("joined");
            expect("direct 2412");
            expect("song false 3");
            System.out.println("Hidden joins, private recovery and reopening passed");
            System.out.println("Huddle session identity, repeated drops, play state and removal passed");
        } finally {
            host.close();
            other.close();
            restarted.close();
        }
    }

    public static void main(String[] args) throws Exception { new ReconnectTest().run(); }
}
