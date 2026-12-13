package dev.player.playlists;

import dev.player.huddle.core.RoomGroup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One live session. Create a folder or playlist only when it has a song to keep. */
public final class HuddleHistory {
    private final PlaylistStore store;
    private final LinkedHashMap<String, Long> played = new LinkedHashMap<>();
    private final List<Target> choices = new ArrayList<>();
    private RoomGroup group;
    private Target master, selected;
    private boolean fresh;

    public HuddleHistory(PlaylistStore store, RoomGroup group) {
        this.store = store;
        this.group = group;
    }

    public String key() { return group.key; }
    public String name() {
        Playlist folder = store.findHuddle(key(), "");
        return folder == null ? store.uniqueName(group.title) : folder.name();
    }

    public List<Playlist> playlists() {
        Playlist folder = store.findHuddle(key(), "");
        return folder == null ? Collections.emptyList() : store.sessions(folder.id);
    }

    public String selection() {
        if (selected == null) return null;
        if (selected.list == null) return selected.name;
        return store.get(selected.list.id) == selected.list ? selected.list.name() : null;
    }

    public void create(String name) {
        if (!name.trim().isEmpty()) select(new Target(null, store.uniqueName(name)));
    }

    /** A null choice returns to All songs. Keep older choices intact. */
    public void choose(Playlist playlist) {
        if (playlist == null) { select(null); return; }
        if (!playlists().contains(playlist)) return;
        for (Target t : choices) if (t.list == playlist) { select(t); return; }
        select(new Target(playlist, playlist.name()));
    }

    private void select(Target target) {
        if (selected != null) {
            selected.through = played.size();
            if (selected.list == null && played.isEmpty()) choices.remove(selected);
        }
        selected = target;
        if (target == null) return;
        if (!choices.contains(target)) choices.add(target);
        target.through = Integer.MAX_VALUE;
        if (master != null) target.backfill();
    }

    /** An explicit playlist stays with its original group. Never add another group's songs to it. */
    public void update(RoomGroup next) {
        if (!group.event.equals(next.event) || key().equals(next.key)) return;
        if (master != null && choices.isEmpty()) {
            Playlist old = master.list;
            if (old.songIds.removeAll(master.added)) store.touch(old);
            if (fresh && old.songIds.isEmpty() && store.sessions(old.id).isEmpty()) store.delete(old);
        }
        group = next;
        choices.clear();
        selected = null;
        if (master != null) {
            openFolder();
            master.backfill();
        }
    }

    private void openFolder() {
        fresh = store.findHuddle(key(), "") == null;
        master = new Target(store.huddle(key(), "", group.title), group.title);
    }

    public void reserve(String key) { played.putIfAbsent(key, null); }

    public void saved(String key, long id) {
        if (id < 0 || played.get(key) != null) return;
        played.put(key, id);
        if (master == null) openFolder();
        master.insert(key, id);
        for (Target target : choices) target.insert(key, id);
    }

    private final class Target {
        Playlist list;
        final String name;
        final Set<Long> added = new HashSet<>();
        int through = Integer.MAX_VALUE;

        Target(Playlist list, String name) {
            this.list = list;
            this.name = name;
        }

        private void open() {
            if (list == null) list = store.huddle(key(), UUID.randomUUID().toString(), name);
        }

        void backfill() {
            open();
            Set<Long> have = new HashSet<>(list.songIds);
            int before = list.songIds.size();
            for (Long id : played.values()) if (id != null && have.add(id)) {
                list.songIds.add(id);
                added.add(id);
            }
            if (list.songIds.size() != before) store.touch(list);
        }

        /** A download can finish after a later song or a change of destination. */
        void insert(String key, long id) {
            if (list != null && (store.get(list.id) != list || list.songIds.contains(id))) return;
            boolean found = false;
            int count = 0, index = -1;
            for (var entry : played.entrySet()) {
                if (++count > through) break;
                Long next = entry.getValue();
                if (found && next != null && added.contains(next)) {
                    index = list.songIds.indexOf(next);
                    if (index >= 0) break;
                }
                if (entry.getKey().equals(key)) found = true;
            }
            if (!found) return;
            open();
            list.songIds.add(index < 0 ? list.songIds.size() : index, id);
            added.add(id);
            store.touch(list);
        }
    }
}
