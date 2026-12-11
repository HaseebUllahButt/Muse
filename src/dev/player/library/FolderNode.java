package dev.player.library;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One directory in the folder tree: its sub-folders that hold music and the songs directly inside it. */
public final class FolderNode {
    public final String path, name;
    /** Folded sort key of the name. */
    public final String key;
    public final FolderNode parent;
    /** Sub-folders by name; filled while the tree is built, read-only afterwards. */
    public final List<FolderNode> children = new ArrayList<>();
    /** Songs directly in this folder, in file name order (empty if none). */
    public List<Song> songs = Collections.emptyList();
    /** Songs in this folder and all sub-folders. */
    int total;
    private List<Song> all;

    FolderNode(String path, String name, FolderNode parent) {
        this.path = path;
        this.name = name;
        this.key = Text.fold(name);
        this.parent = parent;
    }

    /** Number of songs here and below. */
    public int totalSongs() { return total; }

    /** Every song here and below: this folder's songs first, then each sub-folder in order. */
    public List<Song> allSongs() {
        if (all == null) {
            ArrayList<Song> out = new ArrayList<>(total);
            collect(this, out);
            all = Collections.unmodifiableList(out);
        }
        return all;
    }

    private static void collect(FolderNode n, List<Song> out) {
        out.addAll(n.songs);
        for (FolderNode c : n.children) collect(c, out);
    }

    @Override public String toString() { return path; }
}
