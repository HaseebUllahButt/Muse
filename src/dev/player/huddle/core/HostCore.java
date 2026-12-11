package dev.player.huddle.core;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The phone that runs the session. Guests follow its song, position and play state. */
public final class HostCore implements Server.Control, Conn.Handler {
    public static final int VERSION = 1;

    public interface Events {
        void onMembersChanged();
        /** A guest pressed play, pause, next, prev or seek (arg = ms). */
        void onCommand(Member m, String cmd, int arg);
        /** A guest wants to play one of its songs for everyone. */
        void onOffer(Member m, TrackInfo t);
    }

    public static final class Member {
        public final String id, name;
        public final Conn conn;
        public final int filePort;
        /** "ready", "loading", "playing" and so on; progress 0..100 or -1; errMs = last sync error. */
        public volatile String status = "joining";
        public volatile int progress = -1, errMs;

        Member(String id, String name, Conn conn, int filePort) {
            this.id = id; this.name = name; this.conn = conn; this.filePort = filePort;
        }
    }

    public final String roomName, roomId;
    public final List<Member> members = new CopyOnWriteArrayList<>();
    private final Server server;
    private final Events events;
    private volatile Msg track = new Msg("track"), next = new Msg("next"), state;

    public HostCore(String roomName, String roomId, Files.Source files, Events events) throws IOException {
        this.roomName = roomName;
        this.roomId = roomId;
        this.events = events;
        server = new Server(files, this);
    }

    public int port() { return server.port(); }

    public void setTrack(TrackInfo t) { track = t == null ? new Msg("track") : t.into(new Msg("track")); broadcast(track); }

    public void setNext(TrackInfo t) { next = t == null ? new Msg("next") : t.into(new Msg("next")); broadcast(next); }

    /** Song key is heard at position posUs when the host clock (System.nanoTime) reads atNs. */
    public void sendState(String key, boolean playing, long posUs, long atNs) {
        state = new Msg("state").put("key", key).put("play", playing).put("pos", posUs).put("at", atNs);
        broadcast(state);
    }

    public void kick(Member m) { m.conn.send(new Msg("bye").put("why", "removed")); m.conn.close(); }

    /** Gets a guest's song file (after an offer). */
    public boolean fetchFrom(Member m, String key, String what, File dest, Files.Progress p) {
        return Files.fetch(m.conn.remoteIp(), m.filePort, key, what, dest, p);
    }

    public void close() {
        for (Member m : members) { m.conn.send(new Msg("bye").put("why", "ended")); m.conn.close(); }
        server.close();
    }

    private void broadcast(Msg m) { for (Member x : members) x.conn.send(m); }

    private void sendMembers() {
        StringBuilder b = new StringBuilder();
        for (Member x : members) { if (b.length() > 0) b.append('\n'); b.append(x.name); }
        broadcast(new Msg("members").put("names", b.toString()));
        events.onMembersChanged();
    }

    @Override public void onHello(Conn c, Msg hello) {
        if (hello.integer("v") != VERSION) {
            c.send(new Msg("bye").put("why", "version"));
            c.close();
            return;
        }
        for (Member old : members) if (old.id.equals(hello.str("id"))) old.conn.close();   // same phone again
        Member m = new Member(hello.str("id"), hello.str("name"), c, hello.integer("fport"));
        c.tag = m;
        c.send(new Msg("welcome").put("room", roomName).put("rid", roomId));
        c.send(track);
        c.send(next);
        Msg s = state;
        if (s != null) c.send(s);
        members.add(m);
        c.start(this);
        sendMembers();
    }

    @Override public void onMsg(Conn c, Msg m) {
        long got = System.nanoTime();
        Member who = (Member) c.tag;
        switch (m.type) {
            case "ping":
                c.send(new Msg("pong").put("t0", m.str("t0")).put("t1", got).put("t2", System.nanoTime()));
                break;
            case "status":
                who.status = m.str("s");
                who.progress = m.has("p") ? m.integer("p") : -1;
                who.errMs = m.integer("err");
                events.onMembersChanged();
                break;
            case "cmd":
                events.onCommand(who, m.str("c"), m.integer("arg"));
                break;
            case "offer":
                TrackInfo t = TrackInfo.from(m);
                if (t != null) events.onOffer(who, t);
                break;
            case "bye":
                c.close();
                break;
        }
    }

    @Override public void onClosed(Conn c) {
        if (members.remove((Member) c.tag)) sendMembers();
    }
}
