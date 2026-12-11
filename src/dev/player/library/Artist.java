package dev.player.library;

import java.util.List;

/** All songs and albums of one artist name. */
public final class Artist {
    public final String name;
    public final List<Album> albums;
    public final List<Song> songs;

    Artist(String name, List<Album> albums, List<Song> songs) {
        this.name = name;
        this.albums = albums;
        this.songs = songs;
    }

    @Override public String toString() { return name; }
}
