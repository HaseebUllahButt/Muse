package dev.player.huddle.core;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/** A phone that follows a host. */
public final class GuestCore implements Conn.Handler {
    public interface Events {
        /** Connected; the host must allow us. code shows on both phones. */
        void onWaiting(int code);
        void onJoined(String room);
        /** why: "ended", "removed", "denied", "version", "lost" or "left". */
        void onLeft(String why);
        default void onHotspot(GuestCore source, Msg offer) {}
        default void onFallback(GuestCore source) {}
        default void onOfferFailed(String key) {}
        void onTrack(TrackInfo t);
        void onNext(TrackInfo t);
        /** Song key is heard at posUs when the host clock reads hostNs. */
        default void onPrime(String key, int position, long request) {}
        void onState(String key, boolean playing, long posUs, long hostNs);
        void onMembers(List<String> names);
    }

    public final String host;
    public final int port;
    public final ClockSync clock = new ClockSync();
    private final Events events;
    private volatile Conn conn, standby;
    private volatile Link.Dialer local;
    private volatile boolean leaving;
    private volatile String why = "lost";
    private volatile String token = "";

    private final Link.Dialer dialer;
    private volatile boolean slow;

    public GuestCore(String host, int port, Events events) { this(host, port, null, events); }

    /** dialer = how to reach the host (null = Wi-Fi to host:port). */
    public GuestCore(String host, int port, Link.Dialer dialer, Events events) {
        this.host = host;
        this.port = port;
        this.dialer = dialer;
        this.events = events;
    }

    /** True if the link is slow (Bluetooth): ask for small song copies. */
    public boolean slow() { return slow && local == null; }

    public boolean usingHotspot() { return local != null; }

    private volatile boolean guestAp;
    public boolean canOfferHotspot() { return guestAp; }
    public void offerHotspot(String ssid, String password, boolean wpa3) {
        send(new Msg("guestHotspot").put("ssid", ssid).put("password", password).put("wpa3", wpa3));
    }

    public void requestHotspot() { send(new Msg("hotspotRequest")); }

    private Link.Dialer transfer() {
        Link.Dialer active = local;
        return active != null ? active : dialer != null ? dialer : Link.Tcp.to(host, port, 5000);
    }

    /** Run off the UI thread. Switch only after the host confirms this session. */
    public boolean upgrade(Link.Dialer path, String ticket) {
        Link link = null;
        try {
            link = path.dial();
            Conn fresh = new Conn(link, false);
            if (!fresh.sendNow(new Msg("upgrade").put("ticket", ticket))
                    || !"upgraded".equals(fresh.readOne().type)) return false;
            synchronized (this) {
                if (leaving || conn == null || conn.isClosed() || local != null) return false;
                standby = conn;
                conn = fresh;
                local = path;
                fresh.setIdleLimit(8000);
                fresh.start(this);
                link = null;
                return true;
            }
        } catch (IOException e) { return false; }
        finally { if (link != null) link.close(); }
    }

    public void hotspotLost() {
        Conn current = conn;
        if (local != null && current != null) current.close();
    }

    /** Connects and says hello. Blocking: call off the main thread. */
    public void connect(String name, String id, int filePort) throws IOException { connect(name, id, filePort, 6000); }

    /** Same, with a connect time limit in ms. */
    public void connect(String name, String id, int filePort, int timeoutMs) throws IOException {
        Link l = (dialer != null ? dialer : Link.Tcp.to(host, port, timeoutMs)).dial();
        slow = l.slow();
        // A host that is frozen or gone can accept the link and then say nothing: give up after the time limit.
        java.util.concurrent.atomic.AtomicBoolean locked = new java.util.concurrent.atomic.AtomicBoolean();
        Thread guard = new Thread(() -> {
            try { Thread.sleep(timeoutMs); } catch (InterruptedException e) { return; }
            if (!locked.get()) l.close();
        }, "huddle-lock-guard");
        guard.setDaemon(true);
        guard.start();
        try { conn = new Conn(l, false); }
        finally { locked.set(true); guard.interrupt(); }
        conn.send(new Msg("hello").put("v", HostCore.VERSION).put("name", name).put("id", id).put("fport", filePort)
                .put("slow", slow));
        conn.setIdleLimit(10_000);                         // the host answers every ping
        conn.start(this);
        Thread t = new Thread(this::pingLoop, "huddle-ping");
        t.setDaemon(true);
        t.start();
    }

    /** Converts a host clock time to this phone's System.nanoTime. */
    public long toLocal(long hostNs) { return hostNs - clock.offsetNs(); }

    public void sendCmd(String cmd, int arg) { send(new Msg("cmd").put("c", cmd).put("arg", arg)); }

    public void primed(long request, int leadMs) { send(new Msg("primed").put("id", request).put("lead", leadMs)); }

    public void ready(String key) { send(new Msg("ready").put("key", key)); }

    public void sendStatus(String status, int progress, int errMs) {
        Msg m = new Msg("status").put("s", status).put("err", errMs);
        if (progress >= 0) m.put("p", progress);
        send(m);
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Files.Source> offered = new java.util.concurrent.ConcurrentHashMap<>();

    /** Offer metadata first. Only encode if the host actually requests the audio. */
    public void offer(TrackInfo t, Files.Source source) {
        offered.put(t.key, source);
        send(t.into(new Msg("offer")));
    }

    // Open a second link in the same direction as the original join. This also
    // works when the host cannot dial the guest directly, including Bluetooth.
    private void sendFile(Msg request) {
        Files.Source source = offered.get(request.str("key"));
        if (source == null || leaving) return;
        new Thread(() -> {
            Link link = null;
            try {
                link = transfer().dial();
                Conn upload = new Conn(link, false);
                upload.sendNow(new Msg("upload").put("id", request.str("id")).put("tok", token));
                Files.serve(upload, request, source);
            } catch (IOException ignored) {
                if (link != null) link.close();
            }
        }, "huddle-share").start();
    }

    public boolean fetch(String key, String what, File dest, Files.Progress p) {
        return Files.fetch(transfer(), token, key, what, dest, p);
    }

    public synchronized void leave() {
        leaving = true;
        why = "left";
        if (standby != null) standby.close();
        if (conn != null) conn.sendAndClose(new Msg("bye"));
    }

    private void send(Msg m) { if (conn != null) conn.send(m); }

    private void pingLoop() {
        int n = 0;
        while (conn != null && !conn.isClosed()) {
            conn.send(new Msg("ping").put("t0", System.nanoTime()));
            Conn backup = standby;
            if (backup != null) backup.send(new Msg("ping").put("t0", System.nanoTime()));
            try { Thread.sleep(n++ < 20 ? 150 : 1000); } catch (InterruptedException e) { return; }
        }
    }

    @Override public void onMsg(Conn c, Msg m) {
        switch (m.type) {
            case "hotspot": events.onHotspot(this, m); break;
            case "sendFile": sendFile(m); break;
            case "offerFailed": events.onOfferFailed(m.str("key")); break;
            case "pong":
                if (c == conn) clock.add(m.lng("t0"), m.lng("t1"), m.lng("t2"), System.nanoTime());
                break;
            case "wait": events.onWaiting(c.code); break;
            case "welcome":
                guestAp = m.bool("guestAp");
                token = m.str("tok");
                events.onJoined(m.str("room"));
                break;
            case "track": events.onTrack(TrackInfo.from(m)); break;
            case "next": events.onNext(TrackInfo.from(m)); break;
            case "prime": events.onPrime(m.str("key"), m.integer("pos"), m.lng("id")); break;
            case "state": events.onState(m.str("key"), m.bool("play"), m.lng("pos"), m.lng("at")); break;
            case "members":
                String names = m.str("names");
                events.onMembers(names.isEmpty() ? List.of() : Arrays.asList(names.split("\n")));
                break;
            case "bye":
                why = m.str("why");
                c.close();
                break;
        }
    }

    @Override public synchronized void onClosed(Conn c) {
        if (c != conn) { if (c == standby) standby = null; return; }
        if (!leaving && "lost".equals(why) && standby != null && !standby.isClosed()) {
            conn = standby;
            standby = null;
            local = null;
            events.onFallback(this);
            return;
        }
        if (standby != null) standby.close();
        events.onLeft(leaving ? "left" : why);
    }
}
