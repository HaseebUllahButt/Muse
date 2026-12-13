import dev.player.huddle.core.*;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Local two-way check. The guest has no listening port. */
public class SharingTest implements HostCore.Events, GuestCore.Events {
    private final CompletableFuture<HostCore.Member> joined = new CompletableFuture<>();
    private final CompletableFuture<TrackInfo> offered = new CompletableFuture<>();
    private final CompletableFuture<String> ticket = new CompletableFuture<>();
    private final CompletableFuture<Msg> reverse = new CompletableFuture<>();
    private final CompletableFuture<Void> restored = new CompletableFuture<>();
    private final CompletableFuture<String> command = new CompletableFuture<>();

    public void onJoinRequest(HostCore.Member m) { joined.complete(m); }
    public void onMembersChanged() {}
    public void onHotspotRequest(HostCore.Member m) { m.offerHotspot("Test", "test-only", 1, false); }
    public void onGuestHotspot(HostCore.Member member, Msg offer) {
        if ("Test".equals(offer.str("ssid"))) member.hotspotAddress("192.168.1.2", "192.168.1.1", 47820);
    }
    public void onHotspot(GuestCore source, Msg offer) {
        if (offer.has("address")) reverse.complete(offer);
        else ticket.complete(offer.str("ticket"));
    }
    public void onFallback(GuestCore source) { restored.complete(null); }
    public void onOffer(HostCore.Member m, TrackInfo track) { offered.complete(track); }
    public void onCommand(HostCore.Member m, String cmd, int arg) { command.complete(cmd); }
    public void onWaiting(int code) {}
    public void onJoined(String room) {}
    public void onLeft(String why) {}
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    public void onState(String key, boolean playing, long us, long ns) {}
    public void onMembers(List<String> names, int self) {}

    public static void main(String[] args) throws Exception { new SharingTest().run(args); }

    private void run(String[] args) throws Exception {
        File song = File.createTempFile("huddle-source", ".bin");
        File copy = File.createTempFile("huddle-copy", ".bin");
        File lyrics = File.createTempFile("huddle-lyrics", ".lrc");
        CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
        HostCore host = new HostCore("Host", "test", (k, w) -> {
            if ("switch".equals(k)) {
                started.countDown();
                try { resume.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                return song;
            }
            return "lrc".equals(w) ? lyrics : null;
        }, this);
        GuestCore guest = new GuestCore("127.0.0.1", host.port(), this);
        try {
            Files.write(song.toPath(), new byte[160001]);
            guest.connect("Guest", "test-guest", 0);
            HostCore.Member member = joined.get(5, TimeUnit.SECONDS);
            host.allow(member);
            guest.requestHotspot();
            String keyOnce = ticket.get(5, TimeUnit.SECONDS);
            Link.Dialer path = Link.Tcp.to("127.0.0.1", host.port(), 2000);
            int previous = guest.route();
            CompletableFuture<Boolean> pending = CompletableFuture.supplyAsync(
                    () -> guest.fetch("switch", "file", copy, null));
            if (!started.await(3, TimeUnit.SECONDS)) throw new AssertionError("transfer never started");
            if (guest.upgrade(path, "invalid") || !guest.upgrade(path, keyOnce) || host.members.size() != 1)
                throw new AssertionError("local link upgrade");
            if (guest.route() == previous || pending.get(2, TimeUnit.SECONDS) || copy.length() != 0)
                throw new AssertionError("old transfer survived the upgrade");
            resume.countDown();
            if (!guest.fetch("switch", "file", copy, null) || Files.mismatch(song.toPath(), copy.toPath()) != -1)
                throw new AssertionError("transfer did not recover on the faster link");
            TrackInfo track = new TrackInfo("song", "Song", "Artist", "", "bin", 1000, song.length(), true);
            Files.writeString(lyrics.toPath(), "[00:01.00]Test line");
            File encoded = args.length > 0 ? new File(args[0]) : song;
            String request = args.length > 0 ? OpusFile.NORMAL : "file";
            guest.offer(track, (k, w) -> "lrc".equals(w) ? lyrics : request.equals(w) ? encoded : null);
            String key = offered.get(5, TimeUnit.SECONDS).key;
            if (!host.fetchFrom(member, key, request, copy, null)
                    || Files.mismatch(encoded.toPath(), copy.toPath()) != -1)
                throw new AssertionError("guest song transfer");
            if (!host.fetchFrom(member, key, "lrc", copy, null) || Files.mismatch(lyrics.toPath(), copy.toPath()) != -1)
                throw new AssertionError("guest lyrics transfer");
            Files.delete(copy.toPath());
            if (!guest.fetch(key, "lrc", copy, null) || Files.mismatch(lyrics.toPath(), copy.toPath()) != -1)
                throw new AssertionError("host lyrics transfer");
            guest.hotspotLost();
            restored.get(5, TimeUnit.SECONDS);
            if (guest.usingHotspot() || guest.upgrade(path, keyOnce))
                throw new AssertionError("lost link or reused ticket");
            guest.primed(123, 835);
            guest.sendCmd("pause", 0);
            if (!"pause".equals(command.get(5, TimeUnit.SECONDS)) || member.primed != 123 || member.leadMs != 835)
                throw new AssertionError("timing or guest control");
            if (!guest.canOfferHotspot()) throw new AssertionError("guest hotspot capability");
            Conn backup = member.conn;
            guest.offerHotspot("Test", "test-only", false);
            Msg reply = reverse.get(5, TimeUnit.SECONDS);
            if (!"192.168.1.2".equals(reply.str("address")) || !"192.168.1.1".equals(reply.str("gateway"))
                    || reply.integer("port") != 47820 || !guest.upgrade(path, reply.str("ticket"))
                    || !guest.fetch(key, "lrc", copy, null) || Files.mismatch(lyrics.toPath(), copy.toPath()) != -1
                    || host.members.size() != 1)
                throw new AssertionError("guest hotspot upgrade");
            // Simulate a one-way loss. The host still sees a live socket.
            host.onMsg(backup, new Msg("fallback").put("ticket", keyOnce));
            if (member.conn == backup) throw new AssertionError("Accepted a late fallback");
            host.onMsg(backup, new Msg("fallback").put("ticket", reply.str("ticket")));
            if (member.conn != backup || member.hotspot || host.members.size() != 1)
                throw new AssertionError("Host did not switch to the backup immediately");
            System.out.println("Hotspot transfer, lyrics in both directions, fallback, speaker timing and pause passed");
        } finally {
            resume.countDown();
            guest.leave();
            host.close();
            lyrics.delete();
            song.delete();
            copy.delete();
        }
    }
}
