package dev.player.library;

import java.util.List;

/** Songs directly inside one directory, in file name order. */
public final class Folder {
    /** Full directory path and its last segment. */
    public final String path, name;
    public final List<Song> songs;
    public final String label;

    Folder(String path, List<Song> songs) { this(path, songs, null); }

    Folder(String path, List<Song> songs, String displayName) {
        this.path = path;
        this.name = path.substring(path.lastIndexOf('/') + 1);
        this.songs = songs;
        label = displayName == null ? name : displayName;
    }

    @Override public String toString() { return name; }
}
