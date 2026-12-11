package dev.player.library;

import java.util.List;

/** Songs sharing one MediaStore album id, in disc/track order. */
public final class Album {
    public final long id;
    public final String title, artist;
    public final int year;
    public final List<Song> songs;

    Album(long id, List<Song> songs) {
        Song first = songs.get(0);
        this.id = id;
        this.title = first.album;
        this.artist = first.albumArtist;
        int y = 0;
        for (Song s : songs) y = Math.max(y, s.year);
        this.year = y;
        this.songs = songs;
    }

    @Override public String toString() { return title; }
}
