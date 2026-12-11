package dev.player.library;

import java.util.List;

/** Songs sharing one MediaStore album id, in disc/track order. */
public final class Album {
    public final long id;
    public final String title, artist;
    public final int year;
    public final List<Song> songs;
    /** Folded sort keys of the title and the album artist. */
    public final String key, artistKey;
    /** Newest date added of its songs (seconds) and total length (ms). */
    public final long dateAdded, duration;

    Album(long id, List<Song> songs) {
        Song first = songs.get(0);
        this.id = id;
        this.title = first.album;
        this.artist = first.albumArtist;
        int y = 0;
        long added = 0, dur = 0;
        for (Song s : songs) { y = Math.max(y, s.year); added = Math.max(added, s.dateAdded); dur += s.duration; }
        this.year = y;
        this.dateAdded = added;
        this.duration = dur;
        this.songs = songs;
        this.key = Text.fold(title);
        this.artistKey = Text.fold(artist);
    }

    @Override public String toString() { return title; }
}
