import dev.player.huddle.core.*;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Local two-way check. The guest has no listening port. */
public class SharingTest implements HostCore.Events, GuestCore.Events {
    private final CompletableFuture<HostCore.Member> joined = new CompletableFuture<>();
    private final CompletableFuture<TrackInfo> offered = new CompletableFuture<>();
    private final CompletableFuture<String> command = new CompletableFuture<>();

    public void onJoinRequest(HostCore.Member m) { joined.complete(m); }
    public void onMembersChanged() {}
    public void onOffer(HostCore.Member m, TrackInfo track) { offered.complete(track); }
    public void onCommand(HostCore.Member m, String cmd, int arg) { command.complete(cmd); }
    public void onWaiting(int code) {}
    public void onJoined(String room) {}
    public void onLeft(String why) {}
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    public void onState(String key, boolean playing, long us, long ns) {}
    public void onMembers(List<String> names) {}

    public static void main(String[] args) throws Exception { new SharingTest().run(); }

    private void run() throws Exception {
        File song = File.createTempFile("huddle-source", ".bin");
        File copy = File.createTempFile("huddle-copy", ".bin");
        HostCore host = new HostCore("Host", "test", (k, w) -> null, this);
        GuestCore guest = new GuestCore("127.0.0.1", host.port(), this);
        try {
            Files.write(song.toPath(), new byte[160001]);
            guest.connect("Guest", "test-guest", 0);
            HostCore.Member member = joined.get(5, TimeUnit.SECONDS);
            host.allow(member);
            TrackInfo track = new TrackInfo("song", "Song", "Artist", "", "bin", 1000, song.length(), false);
            guest.offer(track, song, null);
            String key = offered.get(5, TimeUnit.SECONDS).key;
            if (!host.fetchFrom(member, key, "file", copy, null)
                    || Files.mismatch(song.toPath(), copy.toPath()) != -1)
                throw new AssertionError("guest song transfer");
            guest.primed(123, 835);
            guest.sendCmd("pause", 0);
            if (!"pause".equals(command.get(5, TimeUnit.SECONDS)) || member.primed != 123 || member.leadMs != 835)
                throw new AssertionError("timing or guest control");
            System.out.println("Guest song transfer, speaker timing and pause passed");
        } finally {
            guest.leave();
            host.close();
            song.delete();
            copy.delete();
        }
    }
}
