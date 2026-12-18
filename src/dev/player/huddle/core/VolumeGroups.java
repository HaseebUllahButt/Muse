package dev.player.huddle.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import dev.player.huddle.core.HostCore.Member;

/** The host owns the groups. A guest can only join itself and adjust its own group when picked. */
public final class VolumeGroups {
    public static final int LIMIT = HostCore.MAX_MEMBERS + 1;

    public record Group(int id, String name, RoomVolume level, String controller, boolean control, String listeners) {}

    private static final class Channel {
        final int id;
        final String name;
        RoomVolume level;
        Member leader; // null means the host
        Channel(int id, String name, RoomVolume level) {
            this.id = id;
            this.name = name;
            this.level = level;
        }
    }

    private final LinkedHashMap<Integer, Channel> groups = new LinkedHashMap<>();
    private final List<Member> members;
    private final Runnable changed;
    private int nextId, hostGroup, main;
    private volatile List<Group> view = Collections.emptyList();

    VolumeGroups(List<Member> members, Runnable changed) {
        this.members = members;
        this.changed = changed;
    }

    public List<Group> view() { return view; }

    public synchronized int add(String name, RoomVolume level) {
        name = name.replaceAll("[\\p{C}]", "").trim();
        if (!level.shared() || name.isEmpty() || name.length() > 24 || groups.size() >= LIMIT) return 0;
        for (Channel c : groups.values()) if (c.name.equalsIgnoreCase(name)) return 0;
        int id = ++nextId;
        if (groups.isEmpty()) main = id;
        groups.put(id, new Channel(id, name, level));
        publish();
        return id;
    }

    /** Zero ends sharing for everyone. Never reuse an ID that a phone previously agreed to. */
    public synchronized void end(int id) {
        if (id == 0) groups.clear();
        else if (groups.remove(id) == null) return;
        if (id == 0 || hostGroup == id) hostGroup = 0;
        for (Member m : members) if (id == 0 || m.volumeGroup == id) m.volumeGroup = 0;
        publish();
    }

    public synchronized List<Member> candidates(int id) {
        List<Member> result = new ArrayList<>();
        for (Member m : members) if (m.groupControls && m.volumeGroup == id) result.add(m);
        return result;
    }

    public synchronized void delegate(int id, Member member) {
        Channel c = groups.get(id);
        if (c == null || member != null && !candidates(id).contains(member)) return;
        c.leader = member;
        // Earlier builds can only agree to the host's own controls.
        if (id == main && member != null)
            for (Member m : members) if (!m.groupControls) m.volumeGroup = 0;
        publish();
    }

    public synchronized void join(Member who, int id) {
        if (id != 0 && !groups.containsKey(id)) return;
        if (who == null) {
            if (hostGroup == id) return;
            hostGroup = id;
            if (id != main) for (Member m : members) if (!m.groupControls) m.volumeGroup = 0;
        } else {
            if (!members.contains(who) || id == who.volumeGroup) return;
            Channel previous = groups.get(who.volumeGroup);
            if (previous != null && previous.leader == who) previous.leader = null;
            who.volumeGroup = id;
        }
        publish();
    }

    synchronized void disconnected(Member m) {
        Channel c = groups.get(m.volumeGroup);
        if (c == null) return;
        if (c.leader == m) c.leader = null;
        m.volumeGroup = 0;
        publish();
    }

    public synchronized void adjust(Member who, int id, RoomVolume level) {
        Channel c = groups.get(id);
        if (c == null || c.leader != who || !level.shared() || level.equals(c.level)) return;
        if (who != null && (who.volumeGroup != id || !members.contains(who))) return;
        c.level = level;
        publish();
    }

    synchronized void request(Member who, Msg m) {
        if (!who.groupControls) {
            Channel c = groups.get(main);
            if (hostGroup == main && c != null && c.leader == null && "volumeMatch".equals(m.type))
                join(who, m.bool("on") ? main : 0);
        } else if ("volumeMatch".equals(m.type)) join(who, m.integer("group"));
        else adjust(who, m.integer("group"), RoomVolume.read(m));
    }

    private void publish() {
        List<Group> current = new ArrayList<>();
        for (Channel c : groups.values()) {
            ArrayList<String> names = new ArrayList<>();
            if (hostGroup == c.id) names.add("Host");
            for (Member m : members) if (m.volumeGroup == c.id) names.add(m.name);
            current.add(new Group(c.id, c.name, c.level, c.leader == null ? "Host" : c.leader.name,
                    c.leader == null, String.join(", ", names)));
        }
        view = Collections.unmodifiableList(current);
        for (Member m : members) send(m, m.conn);
        changed.run();
    }

    synchronized void send(Member m, Conn link) {
        if (!m.groupControls) {
            Channel c = groups.get(main);
            link.send((hostGroup == main && c != null && c.leader == null ? c.level : RoomVolume.OFF).message());
            return;
        }
        Msg msg = new Msg("volumeGroups").put("count", view.size());
        // One extra field keeps all 16 groups within the message limit and the old rows readable.
        StringBuilder gains = new StringBuilder();
        int i = 0;
        for (Group g : view) {
            RoomVolume v = g.level;
            if (i > 0) gains.append(',');
            gains.append(v.encodedDb());
            boolean control = groups.get(g.id).leader == m;
            msg.put("g" + i++, g.id + "\n" + v.step() + "\n" + v.max() + "\n" + control
                    + "\n" + g.name + "\n" + g.controller + "\n" + g.listeners);
        }
        link.send(msg.put("db", gains));
    }

    static List<Group> read(Msg msg) {
        List<Group> result = new ArrayList<>();
        int count = msg.integer("count");
        if (count < 0 || count > LIMIT) return Collections.emptyList();
        String[] gains = msg.str("db").split(",", LIMIT + 1);
        try {
            for (int i = 0; i < count; i++) {
                String[] fields = msg.str("g" + i).split("\n", -1);
                if (fields.length != 7 || fields[4].length() > 24 || fields[5].length() > 40
                        || fields[6].length() > 768) return Collections.emptyList();
                int id = Integer.parseInt(fields[0]);
                RoomVolume level = RoomVolume.read(new Msg("volume").put("step", fields[1]).put("max", fields[2])
                        .put("db", gains.length == count ? gains[i] : ""));
                if (id <= 0 || !level.shared()) return Collections.emptyList();
                result.add(new Group(id, fields[4], level, fields[5], Boolean.parseBoolean(fields[3]), fields[6]));
            }
        } catch (NumberFormatException e) { return Collections.emptyList(); }
        return result;
    }
}
