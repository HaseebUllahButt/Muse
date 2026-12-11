package dev.player.playlists;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One playlist: a name and an ordered list of song ids. User playlists are edited only through PlaylistStore. */
public final class Playlist {
    /** Our own id (user playlists) or the MediaStore id (phone playlists). */
    public final long id;
    /** True for playlists read from the phone's MediaStore; they are read-only here. */
    public final boolean phone;
    String name;
    final ArrayList<Long> songIds = new ArrayList<>();
    long created, modified;

    Playlist(long id, String name, boolean phone) {
        this.id = id;
        this.name = name;
        this.phone = phone;
    }

    public String name() { return name; }

    /** Song ids in playlist order (read-only view). */
    public List<Long> songIds() { return Collections.unmodifiableList(songIds); }

    /** Last change time, ms since epoch. */
    public long modified() { return modified; }

    @Override public String toString() { return name; }
}
