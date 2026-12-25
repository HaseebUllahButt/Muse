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
        default void onVolumeGroups(List<VolumeGroups.Group> groups) {}
        default void onVoice(int speaker, String name, short[] pcm) {}
        default void onVoice(int speaker, String name, short[] pcm, boolean ends) { onVoice(speaker, name, pcm); }
        default void onVoiceEnd(int speaker) {}
        /** why: "ended", "removed", "denied", "version", "lost" or "left". */
        void onLeft(String why);
        default void onDirect(String ssid, String pass, int frequency) {}
        default void onInternet(Msg offer) {}
        default void onHotspot(GuestCore source, Msg offer) {}
        default void onFallback(GuestCore source) {}
        default void onResync() {}
        default void onChain(String key) {}
        default void onUploadNeeded() {}
        default void onOfferFailed(String key) {}
        void onTrack(TrackInfo t);
        void onNext(TrackInfo t);
        /** Song key is heard at posUs when the host clock reads hostNs. */
        default void onPrime(String key, int position, long request) {}
        void onState(String key, boolean playing, long posUs, long hostNs);
        void onMembers(List<String> names, int self);
        default void onGroup(RoomGroup group) {}
    }

    public final String host;
    public final int port;
    public final ClockSync clock = new ClockSync();
    private final Events events;
    private volatile Conn conn, standby;
    private volatile boolean voice;
    private final java.util.Map<Integer, Voice.Fresh> fresh = new java.util.concurrent.ConcurrentHashMap<>();
    public boolean canTalk() { return voice && !leaving && !conn.isClosed(); }
    public void talk(String audio) { if (canTalk()) conn.voice(0, "", audio, true, Voice.clock()); }
    /** This phone let go of the talk button. Sent after the last voice frame on the same link. */
    public void talkEnd() { if (canTalk()) conn.send(new Msg("voiceEnd")); }
    private String activeUpgrade;
    private volatile Link.Dialer local;
    private volatile boolean leaving;
    private final java.util.Set<Download> downloads = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.Executor aborts = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "huddle-cancel");
        t.setDaemon(true);
        return t;
    });
    private volatile String why = "lost";
    private volatile String token = "";

    /** Only a welcome from the original session can resume playback. Never send its secret back. */
    public static final class Session {
        public final String roomId;
        public final int bluetoothPort;
        private final String key, ticket;

        private Session(Msg welcome) {
            roomId = welcome.str("rid");
            bluetoothPort = welcome.integer("bt");
            key = welcome.str("htok");
            ticket = welcome.str("tok");
        }

        /** Private restart state. These values never go into a join message. */
        public void save(java.util.Properties out) {
            out.setProperty("room", roomId);
            out.setProperty("channel", Integer.toString(bluetoothPort));
            out.setProperty("hostKey", key);
            out.setProperty("guestKey", ticket);
        }

        public static Session restore(java.util.Properties saved) {
            String key = saved.getProperty("hostKey", ""), ticket = saved.getProperty("guestKey", "");
            if (!key.matches("[0-9a-f]{32}") || !ticket.matches("[0-9a-f]{32}"))
                throw new IllegalArgumentException("Incomplete session");
            return new Session(new Msg("welcome").put("rid", saved.getProperty("room"))
                    .put("bt", saved.getProperty("channel")).put("htok", key).put("tok", ticket));
        }

        private boolean matches(Msg welcome) {
            return !key.isEmpty() && roomId.equals(welcome.str("rid")) && key.equals(welcome.str("htok"));
        }
    }

    private volatile Session session;
    public Session session() { return session; }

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

    private volatile boolean guestAp, nearbyRoutes;
    private Link.Dialer standbyPath;
    public boolean canRequestRoutes() { return nearbyRoutes; }

    public void requestRoutes(int attempt) { requestRoutes(attempt, false); }

    /** poorWifi asks for Direct while the shared Wi-Fi link keeps working. */
    public void requestRoutes(int attempt, boolean poorWifi) {
        if (nearbyRoutes) send(new Msg("routes").put("attempt", attempt).put("poorWifi", poorWifi));
    }

    public void offerDirect(String ssid, String password, int freq, int attempt) {
        if (nearbyRoutes && guestAp) send(new Msg("reverseDirect").put("attempt", attempt)
                .put("ssid", ssid).put("password", password).put("freq", freq));
    }

    public boolean canOfferHotspot() { return guestAp; }
    public void offerHotspot(String ssid, String password, boolean wpa3) {
        send(new Msg("guestHotspot").put("ssid", ssid).put("password", password).put("wpa3", wpa3));
    }

    public void requestInternet(String addresses, int attempt) {
        send(new Msg("internetRequest").put("addresses", addresses).put("attempt", attempt));
    }

    public boolean internet() { Conn c = conn; return c != null && c.link.internet(); }

    public void requestHotspot() { requestHotspot(false); }
    public void requestHotspot(boolean direct) {
        send(new Msg("hotspotRequest").put("direct", direct));
    }

    private volatile int route;
    public int route() { return route; }

    private Link.Dialer transfer() {
        Link.Dialer active = local;
        return active != null ? active : dialer != null ? dialer : Link.Tcp.to(host, port, 5000);
    }

    /** Run off the UI thread. Switch only after the host confirms this session. */
    public boolean upgrade(Link.Dialer path, String ticket) {
        return upgrade(path, ticket, false);
    }

    public boolean upgrade(Link.Dialer path, String ticket, boolean lan) {
        return upgrade(path, ticket, lan, route);
    }

    private synchronized boolean canUpgrade(int expectedRoute) {
        return route == expectedRoute && !restoring && !leaving && !stopped && conn != null
                && !conn.isClosed() && (local == null || internet());
    }

    public boolean upgrade(Link.Dialer path, String ticket, boolean lan, int expectedRoute) {
        return upgrade(path, ticket, lan, expectedRoute, () -> true);
    }

    public boolean upgrade(Link.Dialer path, String ticket, boolean lan, int expectedRoute,
                           java.util.function.BooleanSupplier current) {
        if (!current.getAsBoolean() || !canUpgrade(expectedRoute)) return false;
        Link link = null;
        try {
            link = path.dial();
            if (!current.getAsBoolean() || !canUpgrade(expectedRoute)) return false;
            // Bound an unresponsive local handshake without setting a timeout on later file transfers.
            if (link instanceof Link.Tcp tcp) tcp.socket.setSoTimeout(3000);
            Conn fresh = new Conn(link, false);
            if (!current.getAsBoolean() || !canUpgrade(expectedRoute)) return false;
            if (!fresh.sendNow(new Msg("upgrade").put("ticket", ticket).put("lan", lan))
                    || !"upgraded".equals(fresh.readOne().type)) {
                Diag.log("route", link.route() + " upgrade refused");
                return false;
            }
            if (link instanceof Link.Tcp tcp) tcp.socket.setSoTimeout(0);
            synchronized (this) {
                if (!current.getAsBoolean() || !canUpgrade(expectedRoute)) return false;
                activeUpgrade = ticket;
                Conn retired = standby;
                standbyPath = local;
                standby = conn;
                Diag.log("route", "upgraded " + conn.link.route() + " to " + fresh.link.route());
                fresh.acceptsLogs = conn.acceptsLogs;
                conn = fresh;
                local = path;
                route++;
                downloads.forEach(Download::cancel);
                fresh.setIdleLimit(fresh.link.internet() ? 3200 : 4500);
                resync();
                fresh.start(this);
                if (retired != null) aborts.execute(retired::close);
                link = null;
                return true;
            }
        } catch (IOException e) {
            Diag.log("route", "upgrade failed " + e.getClass().getSimpleName());
            return false;
        } finally { if (link != null) link.close(); }
    }

    private boolean restoring;

    /** Drop only the selected upgrade. onClosed restores control over the standby. */
    public synchronized boolean restoreStandby(int expectedRoute) {
        Conn current = conn;
        if (route != expectedRoute || restoring || leaving || stopped || local == null
                || current == null || current.isClosed() || standby == null || standby.isClosed()) return false;
        restoring = true;
        aborts.execute(() -> {
            current.link.abort();
            current.close();
        });
        return true;
    }

    public void hotspotLost() {
        Conn current = conn;
        if (local != null && current != null) current.close();
    }

    /** Connects and says hello. Blocking: call off the main thread. */
    public void connect(String name, String id, int filePort) throws IOException { connect(name, id, filePort, 6000); }

    /** Same, with a connect time limit in ms. */
    public void connect(String name, String id, int filePort, int timeoutMs) throws IOException {
        connect(name, id, filePort, timeoutMs, null);
    }

    public void connect(String name, String id, int filePort, int timeoutMs, Session previous) throws IOException {
        if (leaving) throw new IOException("Cancelled");
        session = previous;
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
        try {
            Conn opened = new Conn(l, false);
            synchronized (this) {
                if (leaving) throw new IOException("Cancelled");
                conn = opened;
            }
        } catch (IOException e) {
            l.close();
            throw e;
        }
        finally { locked.set(true); guard.interrupt(); }
        conn.send(new Msg("hello").put("volumeGroups", true).put("logs", true).put("voice", true).put("voiceEnd", true).put("v", HostCore.VERSION).put("name", name).put("id", id).put("fport", filePort)
                .put("resume", previous == null ? null : conn.resumeProof(previous.ticket))
                .put("slow", slow).put("rid", previous == null ? null : previous.roomId));
        conn.setIdleLimit(10_000);                         // the host answers every ping
        resync();
        conn.start(this);
        Thread t = new Thread(this::pingLoop, "huddle-ping");
        t.setDaemon(true);
        t.start();
    }

    /** Converts a host clock time to this phone's System.nanoTime. */
    public long toLocal(long hostNs) { return hostNs - clock.offsetNs(); }

    public void sendCmd(String cmd, int arg) { send(new Msg("cmd").put("c", cmd).put("arg", arg)); }

    public void joinVolume(int id) { send(new Msg("volumeMatch").put("on", id != 0).put("group", id)); }

    public void setVolume(int id, RoomVolume level) {
        send(new Msg("volumeSet").put("group", id).put("step", level.step()).put("max", level.max()).put("db", level.encodedDb()));
    }

    public void primed(long request, int leadMs) { send(new Msg("primed").put("id", request).put("lead", leadMs)); }

    public void buffered(String key) { send(new Msg("buffered").put("key", key)); }

    public void ready(String key) { send(new Msg("ready").put("key", key)); }

    public void sendStatus(String status, int progress, int errMs) {
        Msg m = new Msg("status").put("s", status).put("err", errMs);
        if (progress >= 0) m.put("p", progress);
        send(m);
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Files.Source> offered = new java.util.concurrent.ConcurrentHashMap<>();

    /** Offer metadata first. Only encode if the host actually requests the audio. */
    public void offer(TrackInfo t, Files.Source source) { offer(t, source, false); }

    /** A queued offer plays after the host's current song instead of replacing it. */
    public void offer(TrackInfo t, Files.Source source, boolean queued) {
        offered.put(t.key, source);
        Msg m = t.into(new Msg("offer"));
        if (queued) m.put("queue", true);
        send(m);
    }

    // Open a second link in the same direction as the original join. This also
    // works when the host cannot dial the guest directly, including Bluetooth.
    private volatile Files.Source updates;
    public volatile String availableUpdate = "";

    public boolean localUpdateLink() { return !leaving && Files.nearby(conn) && !token.isEmpty(); }

    public void shareUpdate(String tag, Files.Source source) {
        updates = source;
        if (localUpdateLink()) send(new Msg("update").put("tag", tag));
    }

    private void sendFile(Msg request) {
        boolean update = Files.UPDATE.equals(request.str("what"));
        if (update && (!localUpdateLink() || Files.busy())) return;
        Files.Source source = update ? updates : offered.get(request.str("key"));
        if (source == null || leaving) return;
        new Thread(() -> {
            Link link = null;
            try {
                link = transfer().transfer();
                Conn upload = new Conn(link, false);
                upload.sendNow(new Msg("upload").put("id", request.str("id")).put("tok", token));
                Files.serve(upload, request, source);
            } catch (IOException ignored) {
                if (link != null) link.close();
                Diag.log("transfer", "upload link failed " + ignored.getClass().getSimpleName());
            }
        }, "huddle-share").start();
    }

    /** Register before queueing work so a skip also cancels pending connections and lyrics. */
    public Download download(String key) {
        Download d = new Download(key);
        downloads.add(d);
        return d;
    }

    public void prioritize(String key) {
        for (Download d : downloads) if (!key.equals(d.key)) d.cancel();
    }

    public final class Download implements AutoCloseable {
        private final String key;
        private final Conn owner = conn;
        private volatile boolean cancelled;
        private volatile Link active;
        private boolean failedLink;
        private volatile boolean audioReceived;
        public boolean audioReceived() { return audioReceived; }
        public boolean failedLink() { return failedLink; }

        private Download(String key) { this.key = key; }

        public boolean cancelled() {
            return cancelled || leaving || owner == null || owner != conn || owner.isClosed();
        }

        private void cancel() {
            if (!cancelled) Diag.log("transfer", "cancel on song or route change");
            cancelled = true;
            Link link = active;
            // A Bluetooth close can block. Never call the transport from the screen thread.
            if (link != null) aborts.execute(link::abort);
        }

        public boolean fetch(String what, File dest, Files.Progress p) {
            if (cancelled() || token.isEmpty()) return false;
            Link.Dialer path = () -> {
                if (cancelled()) throw new IOException("Song or connection changed");
                Link link = transfer().transfer();
                active = link;
                if (cancelled()) {
                    link.abort();
                    throw new IOException("Song or connection changed");
                }
                return link;
            };
            // The control link can survive a reset of the separate song connection.
            // Retry once on the same local upgrade. A route change owns its own restart.
            boolean retry = local != null && !owner.link.internet() && OpusFile.audio(what);
            while (!cancelled()) try {
                return Files.receiveOnce(null, path, token, key, what, dest, (done, total) -> {
                    owner.fileProgress();
                    if (done == total && OpusFile.audio(what)) audioReceived = true;
                    if (p != null) p.on(done, total);
                }, this::cancelled);
            } catch (IOException e) {
                if (cancelled()) return false;
                if (!retry) {
                    failedLink = true;
                    System.err.println("huddle fetch: " + e);
                    return false;
                }
                Diag.log("transfer", "retry on Wi-Fi " + e.getClass().getSimpleName());
                retry = false;
                System.err.println("huddle fetch: retrying on Wi-Fi after " + e.getClass().getSimpleName());
            } finally {
                active = null;
            }
            return false;
        }

        @Override public void close() { downloads.remove(this); }
    }

    public boolean fetch(String key, String what, File dest, Files.Progress p) {
        try (Download d = download(key)) { return d.fetch(what, dest, p); }
    }

    public synchronized void leave() {
        leaving = true;
        why = "left";
        downloads.forEach(Download::cancel);
        if (standby != null) standby.close();
        if (conn != null) conn.sendAndClose(new Msg("bye"));
    }

    private void send(Msg m) { if (conn != null) conn.send(m); }

    private final Object probes = new Object();
    private int burst = 24;
    private volatile boolean stopped;

    /** Start measuring the new path now, even if the control socket survived. */
    public void resync() {
        synchronized (probes) {
            clock.reset(System.nanoTime());
            burst = 24;
            probes.notifyAll();
        }
    }

    private void pingLoop() {
        while (!leaving && !stopped) {
            synchronized (probes) {
                Conn active = conn, backup = standby;
                active.send(new Msg("ping").put("t0", System.nanoTime()));
                if (backup != null) backup.send(new Msg("ping").put("t0", System.nanoTime()));
                // Avoid locking every probe to the same Bluetooth radio interval.
                int wait = burst > 0 ? (active.link.slow() ? 85 : 40) : active.link.internet() ? 500 : 950;
                if (burst > 0) burst--;
                try { probes.wait(wait + java.util.concurrent.ThreadLocalRandom.current().nextInt(48)); }
                catch (InterruptedException e) { return; }
            }
        }
    }

    private final LogExchange logs = new LogExchange();

    public java.util.concurrent.CompletableFuture<LogExchange.Report> collectLogs() {
        Conn c = conn;
        return logs.collect(c == null || token.isEmpty() ? java.util.Collections.emptyList() : java.util.Collections.singletonList(c), true, false);
    }

    @Override public void onMsg(Conn c, Msg m) {
        if (leaving || c != conn) return;
        if (token.isEmpty() && !"wait".equals(m.type) && !"welcome".equals(m.type)
                && !"bye".equals(m.type) && !"pong".equals(m.type)) return;
        switch (m.type) {
            case "update":
                if (localUpdateLink() && m.str("tag").length() <= 12) availableUpdate = m.str("tag");
                break;
            case "logAsk": logs.answer(c, m, null); break;
            case "logData": case "logDone": logs.receive(c, m); break;
            case "voice": {
                if (!voice || m.str("name").length() > 40) return;
                short[] pcm = Voice.decode(m.str("audio"));
                if (pcm == null) return;
                int speaker = m.integer("speaker");
                if (m.has("spoken")) {
                    if (fresh.size() > 100) fresh.clear();
                    if (!fresh.computeIfAbsent(speaker, id -> new Voice.Fresh())
                            .accept(m.lng("spoken"), System.nanoTime() / 1_000_000L)) return;
                }
                events.onVoice(speaker, m.str("name"), pcm, m.bool("ends"));
                break;
            }
            case "voiceEnd":
                if (voice) events.onVoiceEnd(m.integer("speaker"));
                break;
            case "internet": events.onInternet(m); break;
            case "hotspot": events.onHotspot(this, m); break;
            case "sendFile":
                if (slow() && OpusFile.audio(m.str("what")) && offered.containsKey(m.str("key")))
                    events.onUploadNeeded();
                sendFile(m);
                break;
            case "offerFailed": events.onOfferFailed(m.str("key")); break;
            case "chain": events.onChain(m.str("key")); break;
            case "resync": if (c == conn) events.onResync(); break;
            case "pong":
                if (c == conn) clock.add(m.lng("t0"), m.lng("t1"), m.lng("t2"), System.nanoTime());
                break;
            case "wait": Diag.log("join", "waiting for approval"); events.onWaiting(c.code); break;
            case "direct":
                if (!token.isEmpty()) events.onDirect(m.str("ssid"), m.str("pass"), m.integer("freq"));
                break;
            case "welcome":
                if (session != null && !session.matches(m)) { c.close(); return; }
                Diag.log("join", "approved on " + c.link.route());
                session = new Session(m);
                // Wi-Fi peers answer every second. Detect a silent route loss before playback drifts.
                if (c.link.internet()) c.setIdleLimit(3200);
                else if (dialer == null) c.setIdleLimit(4500);
                guestAp = m.bool("guestAp");
                nearbyRoutes = m.bool("routes") && !c.link.invited();
                voice = m.bool("voice");
                c.acceptsLogs = m.bool("logs");
                token = m.str("tok");
                events.onJoined(m.str("room"));
                break;
            case "volumeGroups": events.onVolumeGroups(VolumeGroups.read(m)); break;
            case "volume":
                RoomVolume v = RoomVolume.read(m);
                events.onVolumeGroups(v.shared() ? java.util.Collections.singletonList(
                        new VolumeGroups.Group(1, "Main", v, "Host", false, "")) : java.util.Collections.emptyList());
                break;
            case "track": events.onTrack(TrackInfo.from(m)); break;
            case "next": events.onNext(TrackInfo.from(m)); break;
            case "prime": events.onPrime(m.str("key"), m.integer("pos"), m.lng("id")); break;
            case "state": events.onState(m.str("key"), m.bool("play"), m.lng("pos"), m.lng("at")); break;
            case "group": {
                RoomGroup group = RoomGroup.read(m);
                if (group != null) events.onGroup(group);
                break;
            }
            case "members":
                String names = m.str("names");
                events.onMembers(names.isEmpty() ? java.util.Collections.emptyList() : Arrays.asList(names.split("\n")), m.integer("self"));
                break;
            case "bye":
                why = m.str("why");
                c.close();
                break;
        }
    }

    @Override public synchronized void onClosed(Conn c) {
        if (c != conn) { if (c == standby) standby = null; return; }
        restoring = false;
        route++;
        downloads.forEach(Download::cancel);
        if (!leaving && "lost".equals(why) && standby != null && !standby.isClosed()) {
            conn = standby;
            Diag.log("route", c.link.route() + " dropped, restored " + conn.link.route());
            standby = null;
            local = standbyPath;
            standbyPath = null;
            resync();
            conn.send(new Msg("fallback").put("ticket", activeUpgrade));
            activeUpgrade = null;
            events.onFallback(this);
            return;
        }
        if (standby != null) standby.close();
        stopped = true;
        String reason = switch (why) {
            case "lost", "left", "ended", "removed", "hidden", "denied", "version", "full" -> why;
            default -> "other";
        };
        Diag.log("join", c.link.route() + " closed " + (leaving ? "left" : reason));
        events.onLeft(leaving ? "left" : why);
    }
}
