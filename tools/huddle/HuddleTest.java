import dev.player.huddle.core.*;

import java.io.File;
import java.util.List;

/**
 * Laptop stand-in for a second phone, to test Huddle with one phone.
 *   host:  java HuddleTest host "<file>" <durationMs> <seconds>   (phone joins with --es huddle_join <laptop-ip>:47820)
 *   guest: java HuddleTest guest <phone-ip>:<port> <seconds>
 * The host script: plays from 0, pauses at 20 s, plays at 25 s, jumps to 60 s at 32 s.
 */
public class HuddleTest {
    static volatile boolean playing = true;
    static volatile long posUs, atNs = System.nanoTime();

    static long now() { return System.nanoTime(); }
    static long pos() { return playing ? posUs + (now() - atNs) / 1000 : posUs; }
    static void set(boolean play, long p) { posUs = p; atNs = now(); playing = play; }

    public static void main(String[] a) throws Exception {
        if (a[0].equals("host")) host(new File(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
        else guest(a[1], Integer.parseInt(a[2]));
    }

    static void host(File f, int dur, int secs) throws Exception {
        String name = f.getName().replaceFirst("\\.[^.]+$", "");
        String artist = name.contains(" - ") ? name.substring(0, name.indexOf(" - ")) : "Unknown";
        String title = name.contains(" - ") ? name.substring(name.indexOf(" - ") + 3) : name;
        String ext = f.getName().substring(f.getName().lastIndexOf('.') + 1).toLowerCase();
        TrackInfo t = new TrackInfo(TrackInfo.keyFor(f.length(), dur, title, artist), title, artist, "", ext, dur, f.length(), false);
        HostCore[] h0 = new HostCore[1];
        HostCore h = new HostCore("Laptop", "laptop01", (k, w) -> k.equals(t.key) && w.equals("file") ? f : null,
                new HostCore.Events() {
                    public void onMembersChanged() { }
                    public void onJoinRequest(HostCore.Member m) { System.out.println("JOIN REQUEST " + m.name + " code " + m.code() + " -> allow"); new Thread(() -> h0[0].allow(m)).start(); }
                    public void onCommand(HostCore.Member m, String c, int arg) { System.out.println("CMD from " + m.name + ": " + c + " " + arg); }
                    public void onOffer(HostCore.Member m, TrackInfo o) { System.out.println("OFFER " + o); }
                });
        h0[0] = h;
        System.out.println("hosting on port " + h.port() + ", song " + t + " key " + t.key);
        set(false, 0);
        h.setTrack(t);
        long start = now();
        boolean started = false, paused = false, resumed = false, jumped = false;
        while ((now() - start) / 1e9 < secs) {
            double s = (now() - start) / 1e9;
            boolean anyReady = false;
            for (HostCore.Member m : h.members) anyReady |= !m.status.equals("loading") && !m.status.equals("joining");
            if (!started && anyReady) { started = true; start = now(); set(true, 0); System.out.println("== PLAY from 0"); s = 0; }
            if (started && !paused && s > 20) { paused = true; set(false, pos()); System.out.println("== PAUSE"); }
            if (started && !resumed && s > 25) { resumed = true; set(true, posUs); System.out.println("== PLAY"); }
            if (started && !jumped && s > 32) { jumped = true; set(true, 60_000_000); System.out.println("== JUMP to 60 s"); }
            h.sendState(t.key, playing, pos(), now());
            StringBuilder b = new StringBuilder(String.format("t=%5.1f host pos %6.2f s |", s, pos() / 1e6));
            for (HostCore.Member m : h.members) b.append(' ').append(m.name).append(": ").append(m.status)
                    .append(m.progress >= 0 ? " " + m.progress + "%" : "").append(" err ").append(m.errMs).append(" ms");
            System.out.println(b);
            Thread.sleep(1000);
        }
        h.close();
    }

    static void guest(String hp, int secs) throws Exception {
        String[] p = hp.split(":");
        final TrackInfo[] cur = new TrackInfo[1], nxt = new TrackInfo[1];
        final long[] st = new long[3];
        GuestCore[] g = new GuestCore[1];
        g[0] = new GuestCore(p[0], Integer.parseInt(p[1]), new GuestCore.Events() {
            public void onWaiting(int code) { System.out.println("waiting for host, code " + code); }
            public void onJoined(String room) { System.out.println("joined " + room); }
            public void onLeft(String why) { System.out.println("left: " + why); }
            public void onTrack(TrackInfo t) { System.out.println("track " + t); cur[0] = t; }
            public void onNext(TrackInfo t) { System.out.println("next " + t + (t == null ? "" : " (" + t.ext + ", " + t.size / 1024 + " KB)")); nxt[0] = t; }
            public void onState(String key, boolean play, long pos, long at) { st[0] = play ? 1 : 0; st[1] = pos; st[2] = at; }
            public void onMembers(List<String> n, int self) { System.out.println("members " + n); }
        });
        g[0].connect("Laptop", "laptop-guest", 0);
        long start = now();
        boolean fetched = false;
        while ((now() - start) / 1e9 < secs) {
            if (!fetched && cur[0] != null && g[0].clock.samples() > 5) {
                fetched = true;
                boolean small = System.getenv("SMALL") != null;      // ask for the small Opus copy (slow links)
                File out = new File("/tmp/huddle-got." + (small ? "opus" : cur[0].ext));
                long t0 = now();
                boolean ok = g[0].fetch(cur[0].key, small ? "small" : "file", out, null);
                System.out.printf("download %s: %s, %.1f MB in %.2f s%n", cur[0].title, ok, out.length() / 1e6, (now() - t0) / 1e9);
                g[0].sendStatus("sync", -1, 0);
            }
            if (nxt[0] != null) {
                TrackInfo n = nxt[0];
                nxt[0] = null;
                File out = new File("/tmp/huddle-next." + n.ext);
                long t0 = now();
                boolean ok = g[0].fetch(n.key, "file", out, null);
                System.out.printf("download next %s: %s, %s %.1f MB in %.2f s%n", n.title, ok, n.ext, out.length() / 1e6, (now() - t0) / 1e9);
            }
            long hostNow = now() + g[0].clock.offsetNs();
            double hostPos = (st[1] + (st[0] == 1 ? (hostNow - st[2]) / 1000 : 0)) / 1e6;
            System.out.printf("clock offset %d ms, best rtt %.1f ms, samples %d | host %s at %.2f s%n",
                    g[0].clock.offsetNs() / 1_000_000, g[0].clock.bestRttNs() / 1e6, g[0].clock.samples(),
                    st[0] == 1 ? "playing" : "paused", hostPos);
            Thread.sleep(1000);
        }
        g[0].leave();
    }
}
