package dev.player.playlists;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One playlist: a name and an ordered list of song ids. User playlists are edited only through PlaylistStore. */
public final class Playlist {
    public final long id;
    String name;
    final ArrayList<Long> songIds = new ArrayList<>();
    long created, modified;
    String group = "", event = "";

    public boolean huddleFolder() { return !group.isEmpty() && event.isEmpty(); }
    public boolean sessionOf(Playlist folder) {
        return folder.huddleFolder() && !event.isEmpty() && group.equals(folder.group);
    }

    Playlist(long id, String name) {
        this.id = id;
        this.name = name;
    }

    public String name() { return name; }

    /** Song ids in playlist order (read-only view). */
    public List<Long> songIds() { return Collections.unmodifiableList(songIds); }

    /** Last change time, ms since epoch. */
    public long modified() { return modified; }

    @Override public String toString() { return name; }
}
