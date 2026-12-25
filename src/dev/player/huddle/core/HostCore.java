package dev.player.huddle.core;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.List;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The phone that runs the session. Guests follow its song, position and play state.
 * A new phone waits until the host allows it; only allowed phones get songs.
 */
public final class HostCore implements Server.Control, Server.Gate, Conn.Handler {
    // Both sides must request Opus. Earlier hosts can respond with an original instead.
    public static final int VERSION = 3;
    /** Most phones in one Huddle, and most waiting to be let in. */
    public static final int MAX_MEMBERS = 15, MAX_WAITING = 8;

    public interface Events {
        void onMembersChanged();
        default void onVolumesChanged(HostCore host) {}
        default void onVoice(HostCore host, int speaker, String name, short[] pcm) {}
        /** ends: this speaker sends voiceEnd on release, so the listener can wait through radio gaps. */
        default void onVoice(HostCore host, int speaker, String name, short[] pcm, boolean ends) { onVoice(host, speaker, name, pcm); }
        default void onVoiceEnd(HostCore host, int speaker) {}
        default void onInternetRequest(Member member, Msg request) {}
        default void onHotspotRequest(Member member) {}
        default void onHotspotRequest(Member member, boolean direct) { onHotspotRequest(member); }
        default void onRoutes(Member member, int attempt) {}
        default void onReverseDirect(Member member, Msg offer) {}
        default void onGuestHotspot(Member member, Msg offer) {}
        /** A phone asks to join. Call allow() or deny(). */
        void onJoinRequest(Member m);
        /** A guest pressed play, pause, next, prev or seek (arg = ms). */
        void onCommand(Member m, String cmd, int arg);
        /** A guest wants to play one of its songs for everyone. */
        void onOffer(Member m, TrackInfo t);
        /** A guest wants a song played after the current one and earlier queued songs. */
        default void onQueueOffer(Member m, TrackInfo t) { onOffer(m, t); }
    }

    private static boolean playbackReport(String status) {
        return "sync".equals(status) || "together".equals(status) || "catch".equals(status);
    }

    public static final class Member {
        public final String id, name;
        private final Voice.Limit voiceLimit = new Voice.Limit();
        private final Voice.Fresh voiceFresh = new Voice.Fresh();
        private int speaker;
        private boolean voiceEnd;
        public volatile Conn conn;
        private volatile Conn standby;
        private String upgradeKey, activeUpgrade;
        public volatile boolean hotspot;
        private boolean standbyUpgrade;
        public volatile boolean lan;
        /** The listener reported that its shared Wi-Fi link cannot keep up. */
        private volatile boolean poorWifi;

        public boolean canImprove() {
            return !conn.link.invited() && (slow || conn.link.internet() || poorWifi && !hotspot);
        }

        public synchronized void reverseAddress(String address, int port, int attempt) {
            if (!canImprove()) return;
            upgradeKey = address == null ? null : randomToken();
            conn.send(new Msg("hotspot").put("reverse", true).put("attempt", attempt)
                    .put("address", address).put("port", port).put("ticket", upgradeKey));
        }
        private volatile boolean left;

        public synchronized void offerInternet(String addresses, String secret, int attempt) {
            if (!slow || hotspot) return;
            upgradeKey = randomToken();
            conn.send(new Msg("internet").put("addresses", addresses).put("secret", secret)
                    .put("ticket", upgradeKey).put("attempt", attempt));
        }

        public synchronized void offerHotspot(String ssid, String password, int port, boolean wpa3) {
            upgradeKey = ssid == null ? null : randomToken();
            conn.send(new Msg("hotspot").put("ssid", ssid).put("password", password)
                    .put("port", port).put("wpa3", wpa3).put("ticket", upgradeKey));
        }

        public synchronized void hotspotAddress(String address, String gateway, int port) {
            upgradeKey = randomToken();
            conn.send(new Msg("hotspot").put("address", address).put("gateway", gateway)
                    .put("port", port).put("ticket", upgradeKey));
        }

        public final int filePort;
        final String token = randomToken();
        /** "joining", "loading", "sync" and so on; progress 0..100 or -1; errMs = last sync error. */
        public volatile String status = "joining", readyKey = "", bufferedKey = "";
        /** A listener with a local audio interruption will catch up after the group starts. */
        public boolean interrupted() { return "interrupted".equals(status); }
        public volatile long primed;
        public volatile int leadMs;
        public volatile int progress = -1, errMs;
        boolean groupControls;
        int volumeGroup;
        private volatile long statusAt, disconnectedAt;
        public String displayStatus(long now) {
            if (!conn.responding(now)) return "silent";
            String current = status;
            if (playbackReport(current) && now - statusAt >= 3_000_000_000L)
                return "checking";
            return current;
        }
        /** On a slow link (Bluetooth). */
        public volatile boolean slow;
        public volatile String availableUpdate = "";
        public boolean localUpdateLink() { return !left && Files.nearby(conn); }

        public void shareUpdate(String tag) {
            if (localUpdateLink()) conn.send(new Msg("update").put("tag", tag));
        }

        Member(String id, String name, Conn conn, int filePort) {
            this.id = id; this.name = name; this.conn = conn; this.filePort = filePort;
        }

        /** 4 digits that also show on the guest's screen. */
        public int code() { return conn.code; }
    }

    private int nextSpeaker;
    public boolean canTalk() {
        for (Member m : members) if (m.speaker != 0 && !m.conn.isClosed()) return true;
        return false;
    }

    public void talk(String audio) { relay(null, audio, Voice.clock()); }
    /** The host let go of the talk button. */
    public void talkEnd() { relayEnd(null); }

    private void relay(Member sender, String audio, long spoken) {
        for (Member m : members) if (m != sender && m.speaker != 0)
            m.conn.voice(sender == null ? 0 : sender.speaker, sender == null ? roomName : sender.name, audio,
                    sender == null || sender.voiceEnd, spoken);
    }

    private void relayEnd(Member sender) {
        for (Member m : members) if (m != sender && m.speaker != 0)
            m.conn.send(new Msg("voiceEnd").put("speaker", sender == null ? 0 : sender.speaker));
    }

    public final String roomName, roomId;
    public final List<Member> members = new CopyOnWriteArrayList<>();
    public final List<Member> waiting = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Member> missing = new ConcurrentHashMap<>();
    public boolean hasListeners() { return !members.isEmpty() || !missing.isEmpty(); }
    public int connectedCount(long now) {
        int count = 1; // host
        for (Member m : members) if (m.conn.responding(now)) count++;
        return count;
    }
    public List<Member> reconnecting() { return new java.util.ArrayList<>(missing.values()); }

    private final java.util.Set<String> lost = ConcurrentHashMap.newKeySet();
    private volatile boolean transferFailed;
    public boolean hadFailure() { return transferFailed || !missing.isEmpty() || !lost.isEmpty(); }

    /** A lost guest can rejoin. Do not keep playback waiting for a crashed phone forever. */
    public void expireMissing(long now) {
        boolean changed = false;
        for (Member m : missing.values()) {
            if (now - m.disconnectedAt >= 15_000_000_000L && missing.remove(m.id, m)) {
                lost.add(m.id);
                Diag.log("member", "rejoin timed out on " + m.conn.link.route());
                changed = true;
            }
        }
        if (changed) sendMembers();
    }

    private final String hostToken;
    private final java.util.LinkedHashMap<String, String> participants = new java.util.LinkedHashMap<>();
    private final String event;
    private final long started;
    private volatile RoomGroup group;
    private volatile boolean hidden;
    private final ConcurrentHashMap<String, String> tickets = new ConcurrentHashMap<>();

    public RoomGroup group() { return group; }
    public boolean hidden() { return hidden; }
    @Override public boolean visible(String rid) { return !hidden && roomId.equals(rid); }
    public synchronized void setHidden(boolean value) {
        if (hidden == value) return;
        hidden = value;
        tickets.clear();
        if (value) {
            for (Member m : members) tickets.put(m.id, m.token);
            for (Member m : waiting) deny(m);
        }
    }

    private final Server server;
    private final Events events;
    private volatile Msg direct;
    private volatile int bluetoothPort;
    private volatile Msg track = new Msg("track"), next = new Msg("next"), state;
    public final VolumeGroups volumes;

    public HostCore(String roomName, String roomId, Files.Source files, Events events) throws IOException {
        this(roomName, roomId, files, events, roomId);
    }

    public HostCore(String roomName, String roomId, Files.Source files, Events events, String hostId) throws IOException {
        this(roomName, roomId, files, events, hostId, null);
    }

    /** Restore the same room before opening the listener, including its visibility. */
    public HostCore(String roomName, String roomId, Files.Source files, Events events, String hostId,
                    Properties saved) throws IOException {
        hostToken = saved == null ? randomToken() : saved.getProperty("hostKey");
        event = saved == null ? java.util.UUID.randomUUID().toString() : saved.getProperty("event");
        started = saved == null ? System.currentTimeMillis() : Long.parseLong(saved.getProperty("started"));
        if (saved != null) {
            if (!roomId.equals(saved.getProperty("room")) || hostToken == null || !hostToken.matches("[0-9a-f]{32}")
                    || event == null || !saved.containsKey("hidden")) throw new IOException("Incomplete session");
            hidden = Boolean.parseBoolean(saved.getProperty("hidden"));
            for (String k : saved.stringPropertyNames()) {
                if (k.startsWith("person.")) participants.put(k.substring(7), saved.getProperty(k));
                if (hidden && k.startsWith("ticket.")) tickets.put(k.substring(7), saved.getProperty(k));
            }
        }
        participants.put(RoomGroup.tag(hostId), roomName);
        this.roomName = roomName;
        this.roomId = roomId;
        this.events = events;
        volumes = new VolumeGroups(members, () -> events.onVolumesChanged(this));
        server = new Server(files, this, this);
    }

    public synchronized void save(Properties out) {
        out.setProperty("room", roomId);
        out.setProperty("hostKey", hostToken);
        out.setProperty("event", event);
        out.setProperty("started", Long.toString(started));
        out.setProperty("hidden", Boolean.toString(hidden));
        participants.forEach((id, name) -> out.setProperty("person." + id, name));
        tickets.forEach((id, key) -> out.setProperty("ticket." + id, key));
    }

    public int port() { return server.port(); }

    /** Takes a guest link that arrived over Bluetooth. */
    public void acceptLink(Link l) { server.accept(l); }

    public void setTrack(TrackInfo t) {
        track = t == null ? new Msg("track") : t.into(new Msg("track"));
        for (Member m : members) {
            m.readyKey = "";
            m.primed = 0;
            if (!m.interrupted()) m.status = "wait";
        }
        broadcast(track);
    }

    public boolean allReady(String key) {
        if (key == null || !missing.isEmpty()) return false;
        long now = System.nanoTime();
        for (Member m : members) {
            if (!m.conn.responding(now)) return false;
            if (!m.interrupted() && (!key.equals(m.readyKey) || "failed".equals(m.status))) return false;
        }
        return true;
    }

    public void setNext(TrackInfo t) {
        next = t == null ? new Msg("next") : t.into(new Msg("next"));
        for (Member m : members) m.bufferedKey = "";
        broadcast(next);
    }

    public boolean canChain() {
        if (!missing.isEmpty()) return false;
        String key = next.str("key");
        long now = System.nanoTime();
        for (Member m : members)
            if (!m.conn.responding(now) || key.isEmpty() || !key.equals(m.bufferedKey)) return false;
        return true;
    }

    private void updateChain() {
        broadcast(new Msg("chain").put("key", canChain() ? next.str("key") : ""));
    }

    public void prime(String key, int position, long request) {
        for (Member m : members) if (!m.interrupted() && m.primed != request && key.equals(m.readyKey))
            m.conn.send(new Msg("prime").put("key", key).put("pos", position).put("id", request));
    }

    public void resync() {
        for (Member m : members) {
            if (playbackReport(m.status)) m.status = "checking";
            m.conn.send(new Msg("resync"));
        }
    }

    /** Ask only Bluetooth listeners to check the host's refreshed Wi-Fi details. */
    public void retrySlowMembers() {
        for (Member m : members)
            if (m.slow && m.canImprove()) m.conn.send(new Msg("resync"));
    }

    /** Song key is heard at position posUs when the host clock (System.nanoTime) reads atNs. */
    public void sendState(String key, boolean playing, long posUs, long atNs) {
        state = new Msg("state").put("key", key).put("play", playing).put("pos", posUs).put("at", atNs);
        broadcast(state);
    }

    /** Share the correct Bluetooth channel even when several sessions use the same phone. */
    public void setBluetoothPort(int port) { bluetoothPort = port; }

    /** Send the temporary group details only on approved, encrypted control links. */
    public synchronized void setDirect(String ssid, String pass, int frequency) {
        direct = new Msg("direct").put("ssid", ssid).put("pass", pass).put("freq", frequency);
        for (Member m : members) if (!m.conn.link.invited()) m.conn.send(direct);
    }

    /** Only an approved nearby listener can request private addresses or a group password. */
    public void offerRoutes(Member member, String addresses, int attempt) {
        synchronized (member) {
            if (!members.contains(member) || !member.canImprove()) return;
            Msg details = direct;
            member.upgradeKey = randomToken();
            Msg reply = new Msg("hotspot").put("routes", true).put("attempt", attempt)
                    .put("lan", addresses).put("port", port()).put("ticket", member.upgradeKey);
            if (details != null && !details.str("ssid").isEmpty()) {
                reply.put("direct", true).put("ssid", details.str("ssid"))
                        .put("password", details.str("pass")).put("freq", details.integer("freq"));
            }
            member.conn.send(reply);
        }
    }

    /** Offer an existing Direct group only to a connected listener. */
    public boolean offerDirect(Member member) {
        Msg details = direct;
        if (details == null || details.str("ssid").isEmpty()) return false;
        synchronized (member) {
            if (member.conn.link.invited() || member.hotspot || !members.contains(member)) return false;
            member.upgradeKey = randomToken();
            return member.conn.send(new Msg("hotspot").put("direct", true).put("ticket", member.upgradeKey)
                    .put("ssid", details.str("ssid")).put("password", details.str("pass"))
                    .put("freq", details.integer("freq")).put("port", port()));
        }
    }

    /** Lets a waiting phone in. */
    public synchronized void allow(Member m) {
        if (!waiting.remove(m) || m.conn.isClosed()) return;
        members.add(m);
        Diag.log("member", "approved on " + m.conn.link.route() + " listeners=" + members.size());
        missing.remove(m.id);
        lost.remove(m.id);
        if (hidden) tickets.put(m.id, m.token);
        participants.putIfAbsent(RoomGroup.tag(m.id), m.name);
        group = new RoomGroup(event, started, participants);
        m.conn.send(new Msg("welcome").put("logs", true).put("voice", m.speaker != 0).put("guestAp", members.size() == 1)
                .put("routes", !m.conn.link.invited()).put("room", roomName)
                .put("rid", roomId).put("bt", bluetoothPort).put("tok", m.token).put("htok", hostToken));
        broadcast(group.message());
        if (direct != null && !m.conn.link.invited()) m.conn.send(direct);
        refreshPlayer(m.conn);
        sendMembers();
    }

    /** Turns a waiting phone away. */
    public void deny(Member m) {
        Diag.log("join", "denied");
        waiting.remove(m);
        m.conn.sendAndClose(new Msg("bye").put("why", "denied"));
        events.onMembersChanged();
    }

    public synchronized void kick(Member m) {
        tickets.remove(m.id, m.token);
        m.left = true;
        if (missing.remove(m.id, m)) sendMembers();
        else end(m, "removed");
    }

    // Closing standby calls onClosed. Take the host lock before the member lock there too.
    private synchronized void end(Member m, String why) {
        Diag.log("member", why + " on " + m.conn.link.route());
        synchronized (m) {
            if (m.standby != null) m.standby.close();
            m.conn.sendAndClose(new Msg("bye").put("why", why));
        }
    }

    // Attach a second transport to the approved member. The original connection
    // stays available until the session ends or its radio goes away.
    @Override public void onUpgrade(Conn c, Msg upgrade) {
        for (Member m : members) {
            Conn retired;
            synchronized (m) {
                if (!upgrade.str("ticket").equals(m.upgradeKey) || m.conn.isClosed()
                        || (m.hotspot && !m.conn.link.internet())) continue;
                m.upgradeKey = null;
                if (!c.sendNow(new Msg("upgraded"))) return;
                c.tag = m;
                m.activeUpgrade = upgrade.str("ticket");
                m.status = "checking";
                retired = m.standby;
                m.standbyUpgrade = m.hotspot;
                m.standby = m.conn;
                Diag.log("route", "member upgraded " + m.conn.link.route() + " to " + c.link.route());
                c.acceptsLogs = m.conn.acceptsLogs;
                m.conn = c;
                m.hotspot = true;
                m.poorWifi = false;
                m.lan = upgrade.bool("lan");
                m.slow = false;
                cancelTransfers(m);
                c.setIdleLimit(10000);
                c.start(this);
                refreshPlayer(c);
            }
            // close() calls onClosed, which takes the host lock before the member lock.
            if (retired != null) retired.close();
            events.onMembersChanged();
            return;
        }
        c.close();
    }

    private void refreshPlayer(Conn link) {
        link.send(track);
        link.send(next);
        Msg latest = state;
        if (latest != null) link.send(latest);
        volumes.send((Member) link.tag, link);
    }

    private record Request(Member member, CompletableFuture<Conn> link, BooleanSupplier cancelled) {
        void cancel() {
            link.thenAcceptAsync(Conn::close);
            link.cancel(false);
        }
    }
    private final ConcurrentHashMap<String, Request> requests = new ConcurrentHashMap<>();

    @Override public void onUpload(Conn c, Msg upload) {
        Request r = requests.get(upload.str("id"));
        if (r == null || !members.contains(r.member) || !r.member.token.equals(upload.str("tok"))
                || !r.link.complete(c)) c.close();
    }

    private void cancelTransfers(Member m) {
        for (Request r : requests.values()) if (r.member == m) r.cancel();
    }

    public void cancelSuperseded() {
        for (Request r : requests.values()) if (r.cancelled.getAsBoolean()) r.cancel();
    }

    public boolean fetchFrom(Member m, String key, String what, File dest, Files.Progress p) {
        return fetchFrom(m, key, what, dest, p, () -> false);
    }

    public boolean fetchFrom(Member m, String key, String what, File dest, Files.Progress p, BooleanSupplier cancelled) {
        Conn before = m.conn;
        if (fetchOnce(m, key, what, dest, p, cancelled)) return true;
        return before != m.conn && fetchOnce(m, key, what, dest, p, cancelled);
    }

    private boolean fetchOnce(Member m, String key, String what, File dest, Files.Progress p, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || !members.contains(m)) return false;
        if (!Files.UPDATE.equals(what) && m.filePort > 0 && !m.slow && !m.conn.link.invited()) // older phones listen on a separate Wi-Fi port
            return Files.fetch(m.conn.remoteIp(), m.filePort, hostToken, key, what, dest, p);
        String id = randomToken();
        Request r = new Request(m, new CompletableFuture<>(), cancelled);
        requests.put(id, r);
        try {
            if (cancelled.getAsBoolean()) return false;
            m.conn.send(new Msg("sendFile").put("chunks", OpusFile.audio(what)).put("id", id).put("key", key).put("what", what));
            Conn c = r.link.get(15, TimeUnit.SECONDS);
            Conn owner = m.conn;
            return Files.receive(c, null, null, key, what, dest, (done, total) -> {
                owner.fileProgress();
                if (p != null) p.on(done, total);
            }, cancelled);
        } catch (Exception e) {
            Diag.log("transfer", "upload request " + (cancelled.getAsBoolean() ? "cancelled" : e.getClass().getSimpleName()));
            return false;
        } finally {
            requests.remove(id);
            r.cancel();
        }
    }

    public void close() {
        for (Member m : members) end(m, "ended");
        for (Member m : waiting) m.conn.sendAndClose(new Msg("bye").put("why", "ended"));
        server.close();
    }

    @Override public boolean allows(String token) {
        for (Member m : members) if (m.token.equals(token)) return true;
        return false;
    }

    private void broadcast(Msg m) { for (Member x : members) x.conn.send(m); }

    private void sendMembers() {
        updateChain();
        List<Member> current = new java.util.ArrayList<>(members);
        StringBuilder b = new StringBuilder(roomName);       // host first
        for (Member x : current) b.append('\n').append(x.name);
        String names = b.toString();
        int self = 1;
        for (Member x : current) x.conn.send(new Msg("members").put("names", names).put("self", self++));
        events.onMembersChanged();
    }

    @Override public synchronized void onHello(Conn c, Msg hello) {
        Diag.log("join", "request on " + c.link.route() + " rejoin=" + hello.has("resume"));
        // A router may have assigned this address to a different Huddle.
        if (hello.has("rid") && !roomId.equals(hello.str("rid"))) { c.close(); return; }
        if (hello.integer("v") != VERSION) {
            c.sendAndClose(new Msg("bye").put("why", "version"));
            return;
        }
        String id = hello.str("id");
        String name = hello.str("name").replaceAll("[\\p{C}]", "").trim();
        if (id.isEmpty() || name.isEmpty()) { c.close(); return; }
        if (hidden) {
            String ticket = tickets.get(id);
            if (ticket == null || !roomId.equals(hello.str("rid")) || !c.resumeProof(ticket).equals(hello.str("resume"))) {
                c.sendAndClose(new Msg("bye").put("why", "hidden"));
                return;
            }
        }
        Member previous = missing.get(id);
        for (Member old : members) if (old.id.equals(id)) previous = old;
        boolean resumed = previous != null && roomId.equals(hello.str("rid"))
                && c.resumeProof(previous.token).equals(hello.str("resume"));
        if (previous != null && (c.link.invited() || previous.conn.link.invited()) && !resumed) {
            c.sendAndClose(new Msg("bye").put("why","denied"));
            return;
        }
        boolean replacing = members.stream().anyMatch(m -> m.id.equals(hello.str("id")));
        if ((!replacing && members.size() >= MAX_MEMBERS) || waiting.size() >= MAX_WAITING) {
            c.sendAndClose(new Msg("bye").put("why", "full"));
            return;
        }
        if (name.length() > 40) name = name.substring(0, 40);
        for (Member old : members) if (old.id.equals(hello.str("id"))) {
            synchronized (old) {
                if (old.standby != null) old.standby.close();
                old.conn.close();
            }
        }
        for (Member old : waiting) if (old.id.equals(hello.str("id"))) { waiting.remove(old); old.conn.close(); }
        Member m = new Member(hello.str("id"), name, c, hello.integer("fport"));
        c.acceptsLogs = hello.bool("logs");
        if (hello.bool("voice")) m.speaker = ++nextSpeaker;
        m.voiceEnd = hello.bool("voiceEnd");
        m.groupControls = hello.bool("volumeGroups");
        m.slow = !c.link.invited() && hello.bool("slow");
        c.tag = m;
        c.setIdleLimit(15_000);                            // guests ping every second
        waiting.add(m);
        c.send(new Msg("wait"));
        c.start(this);
        if (hidden || resumed && c.link.invited()) allow(m); else events.onJoinRequest(m);
        events.onMembersChanged();
    }

    private static final java.util.concurrent.ScheduledExecutorService replies =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "huddle-clock");
                thread.setDaemon(true);
                return thread;
            });

    private final LogExchange logs = new LogExchange();

    public java.util.concurrent.CompletableFuture<LogExchange.Report> collectLogs() {
        java.util.ArrayList<Conn> peers = new java.util.ArrayList<>();
        for (Member m : members) peers.add(m.conn);
        return logs.collect(peers, false, false);
    }

    @Override public void onMsg(Conn c, Msg m) {
        long got = System.nanoTime();
        Member who = (Member) c.tag;
        if ("ping".equals(m.type)) {
            Msg reply = new Msg("pong").put("t0", m.str("t0")).put("t1", got);
            if (c.link.slow() && c == who.conn && members.contains(who)) {
                // An immediate Bluetooth reply often waits a whole radio interval.
                // Vary its phase. The guest subtracts our measured processing time.
                replies.schedule(() -> c.send(reply.put("t2", System.nanoTime())),
                        java.util.concurrent.ThreadLocalRandom.current().nextInt(90), TimeUnit.MILLISECONDS);
            } else c.send(reply.put("t2", System.nanoTime()));
            return;
        }
        // The guest may lose the new route before the host detects a timeout.
        // Only accept the backup's notice for this exact upgrade.
        if ("fallback".equals(m.type)) {
            Conn retired;
            synchronized (who) {
                if (c.isClosed() || !m.str("ticket").equals(who.activeUpgrade)) return;
                // We may have switched first. Until the guest switches too, it
                // ignores track changes on the backup. Send the latest once more.
                if (c == who.conn && who.standby == null) {
                    who.activeUpgrade = null;
                    refreshPlayer(c);
                    return;
                }
                if (c != who.standby) return;
                who.activeUpgrade = null;
                retired = who.conn;
                restore(who);
            }
            retired.link.abort();
            retired.close();
            return;
        }
        if (c != who.conn) return;
        if ("bye".equals(m.type)) { who.left = true; tickets.remove(who.id, who.token); c.close(); return; }
        if (!members.contains(who)) return;                // not allowed in yet
        switch (m.type) {
            case "update":
                if (who.localUpdateLink() && m.str("tag").length() <= 12) who.availableUpdate = m.str("tag");
                break;
            case "logAsk": logs.answer(c, m, members); break;
            case "logData": case "logDone": logs.receive(c, m); break;
            case "voice": {
                if (who.speaker == 0 || !who.voiceLimit.accept(got)) return;
                String audio = m.str("audio");
                short[] pcm = Voice.decode(audio);
                if (pcm == null) return;
                long spoken = m.has("spoken") ? m.lng("spoken") : -1;
                if (spoken >= 0 && !who.voiceFresh.accept(spoken, got / 1_000_000L)) return;
                // Only the host assigns speaker IDs and names. Never echo back to the sender.
                relay(who, audio, spoken);
                events.onVoice(this, who.speaker, who.name, pcm, who.voiceEnd);
                break;
            }
            case "voiceEnd":
                if (who.speaker == 0) return;
                relayEnd(who);
                events.onVoiceEnd(this, who.speaker);
                break;
            case "internetRequest":
                if (who.slow && !who.hotspot) events.onInternetRequest(who, m);
                break;
            case "routes":
                if (c == who.conn) who.poorWifi = m.bool("poorWifi");
                if (who.canImprove()) events.onRoutes(who, m.integer("attempt"));
                break;
            case "reverseDirect":
                if (who.canImprove()) events.onReverseDirect(who, m);
                break;
            case "guestHotspot":
                if (!who.hotspot && c == who.conn) events.onGuestHotspot(who, m);
                break;
            case "hotspotRequest":
                if (!who.hotspot && c == who.conn) events.onHotspotRequest(who, m.bool("direct"));
                break;
            case "primed":
                int lead = m.integer("lead");
                who.leadMs = lead <= 0 ? 900 : Math.min(2000, lead);
                who.primed = m.lng("id");
                break;
            case "buffered":
                if (!next.str("key").equals(m.str("key"))) return;
                who.bufferedKey = m.str("key");
                updateChain();
                events.onMembersChanged();
                break;
            case "ready":
                if (!track.str("key").equals(m.str("key"))) return;
                who.status = "wait";
                who.readyKey = m.str("key");
                events.onMembersChanged();
                break;
            case "status":
                who.statusAt = got;
                who.status = m.str("s");
                if ("failed".equals(who.status)) transferFailed = true;
                who.progress = m.has("p") ? m.integer("p") : -1;
                who.errMs = m.integer("err");
                events.onMembersChanged();
                break;
            case "volumeMatch": case "volumeSet":
                volumes.request(who, m);
                break;
            case "cmd":
                events.onCommand(who, m.str("c"), m.integer("arg"));
                break;
            case "offer":
                TrackInfo t = TrackInfo.from(m);
                if (t != null && m.bool("queue")) events.onQueueOffer(who, t);
                else if (t != null) events.onOffer(who, t);
                break;
        }
    }

    // Caller holds the member lock. Switch before closing the old link so its
    // close callback cannot remove a member who already has a working route.
    private void restore(Member m) {
        Diag.log("route", m.conn.link.route() + " dropped, restored " + m.standby.link.route());
        m.conn = m.standby;
        m.standby = null;
        m.slow = m.conn.link.slow();
        m.hotspot = m.standbyUpgrade;
        m.standbyUpgrade = m.lan = false;
        m.status = "checking";
        cancelTransfers(m);
        refreshPlayer(m.conn);
        events.onMembersChanged();
    }

    @Override public synchronized void onClosed(Conn c) {
        Member m = (Member) c.tag;
        synchronized (m) {
            if (c != m.conn) { if (c == m.standby) m.standby = null; return; }
            if (m.standby != null && !m.standby.isClosed()) {
                restore(m);
                return;
            }
        }
        if (waiting.remove(m)) events.onMembersChanged();
        if (members.contains(m) && !m.left) {
            m.disconnectedAt = System.nanoTime();
            missing.put(m.id, m);
        }
        if (members.remove(m)) {
            volumes.disconnected(m);
            Diag.log("member", (m.left ? "left " : "lost ") + c.link.route() + " listeners=" + members.size());
            cancelTransfers(m);
            sendMembers();
        }
    }

    static String randomToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
