package dev.player.library;

import java.util.List;

/** A named set of songs, used for genres, years and album artists. */
public final class Group {
    /** What the group is: a genre, a year or an album artist. */
    public static final int GENRE = 0, YEAR = 1, ALBUM_ARTIST = 2;

    public final int kind;
    /** Shown name ("Rock", "2019", "Unknown year"). */
    public final String name;
    /** Folded sort key of the name. */
    public final String key;
    /** The year for YEAR groups (0 = unknown), else 0. */
    public final int year;
    public final List<Song> songs;
    /** Albums that hold these songs, by year then title. */
    public final List<Album> albums;

    Group(int kind, String name, int year, List<Song> songs, List<Album> albums) {
        this.kind = kind;
        this.name = name;
        this.key = Text.fold(name);
        this.year = year;
        this.songs = songs;
        this.albums = albums;
    }

    @Override public String toString() { return name; }
}
