package dev.player.playlists;

import dev.player.huddle.core.RoomGroup;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;

/** One live session. Library IDs let both phones include their own songs without extra copies. */
public final class HuddleHistory {
    private final PlaylistStore store;
    private final LinkedHashMap<String, Long> played = new LinkedHashMap<>();
    private final Set<Long> added = new HashSet<>();
    private Playlist master, session;
    private boolean fresh;
    private final boolean separate;
    public final String event;
    public final long started;

    public HuddleHistory(PlaylistStore store, RoomGroup group, boolean separate) {
        this.store = store;
        this.separate = separate;
        event = group.event;
        started = group.started;
        update(group);
    }

    /** If someone else joins, move just this session's additions into the expanded group. */
    public void update(RoomGroup group) {
        if (!event.equals(group.event) || (master != null && master.group.equals(group.key))) return;
        if (master != null) {
            if (master.songIds.removeAll(added)) store.touch(master);
            if (fresh && master.songIds.isEmpty()) store.delete(master);
            added.clear();
        }
        fresh = store.findHuddle(group.key, "") == null;
        master = store.huddle(group.key, "", group.title);
        if (separate) {
            String date = new SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault()).format(new Date(group.started));
            if (session == null) session = store.huddle(group.key, event, master.name() + " · " + date);
            else {
                session.group = group.key;
                store.rename(session, master.name() + " · " + date);
                store.touch(session);
            }
        }
        for (Long id : played.values()) if (id != null && !master.songIds.contains(id)) {
            master.songIds.add(id);
            added.add(id);
        }
        if (!added.isEmpty()) store.touch(master);
    }

    public String name() { return master.name(); }
    public String key() { return master.group; }
    public boolean separate() { return separate; }
    public void reserve(String key) { played.putIfAbsent(key, null); }

    /** Downloads can finish after a later local track. Keep first-play order in both lists. */
    public void saved(String key, long id) {
        if (id < 0 || played.get(key) != null) return;
        played.put(key, id);
        if (insert(master, key, id)) added.add(id);
        if (session != null) insert(session, key, id);
    }

    private boolean insert(Playlist p, String key, long id) {
        if (store.get(p.id) != p || p.songIds.contains(id)) return false;
        int index = p.songIds.size();
        boolean after = false;
        for (var entry : played.entrySet()) {
            Long next = entry.getValue();
            if (after && next != null && (p != master || added.contains(next))) {
                int position = p.songIds.indexOf(next);
                if (position >= 0) { index = position; break; }
            }
            if (entry.getKey().equals(key)) after = true;
        }
        p.songIds.add(index, id);
        store.touch(p);
        return true;
    }
}
