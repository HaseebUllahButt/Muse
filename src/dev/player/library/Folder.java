package dev.player.library;

import java.util.Collections;
import java.util.List;

/** Sender folders keep receipt order. Other folders use file names. */
public final class Folder {
    /** Full directory path and its last segment. */
    public final String path, name;
    public final List<Song> songs;
    public final String label;

    /** Takes ownership of the scan's list. */
    Folder(String path, List<Song> songs, boolean senderFolder, String displayName) {
        songs.sort(senderFolder ? Sort.RECEIVED : Sort.PATH);
        this.path = path;
        this.name = path.substring(path.lastIndexOf('/') + 1);
        this.songs = Collections.unmodifiableList(songs);
        label = displayName == null ? name : displayName;
    }

    @Override public String toString() { return name; }
}
