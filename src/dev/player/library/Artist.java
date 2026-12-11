package dev.player.library;

import java.util.List;

/** All songs and albums of one artist name. */
public final class Artist {
    public final String name;
    /** Albums with at least one song by this artist (or credited to them), by year then title. */
    public final List<Album> albums;
    public final List<Song> songs;
    /** Folded sort key of the name. */
    public final String key;

    Artist(String name, List<Album> albums, List<Song> songs) {
        this.name = name;
        this.albums = albums;
        this.songs = songs;
        this.key = Text.fold(name);
    }

    @Override public String toString() { return name; }
}
