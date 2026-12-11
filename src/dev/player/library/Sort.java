package dev.player.library;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Ready-made comparators and a helper to sort a copy of a list. */
public final class Sort {
    private Sort() {}

    private static final Comparator<String> TEXT = String.CASE_INSENSITIVE_ORDER;

    public static final Comparator<Song> TITLE = (a, b) -> TEXT.compare(a.title, b.title);
    public static final Comparator<Song> ARTIST = (a, b) -> {
        int c = TEXT.compare(a.artist, b.artist);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    /** Disc, then track, then title: the natural order inside an album. */
    public static final Comparator<Song> TRACK = (a, b) -> {
        int c = Integer.compare(a.disc, b.disc);
        if (c == 0) c = Integer.compare(a.track, b.track);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    public static final Comparator<Song> ALBUM = (a, b) -> {
        int c = TEXT.compare(a.album, b.album);
        return c != 0 ? c : TRACK.compare(a, b);
    };
    public static final Comparator<Song> YEAR = (a, b) -> {
        int c = Integer.compare(a.year, b.year);
        return c != 0 ? c : ALBUM.compare(a, b);
    };
    /** Newest first. */
    public static final Comparator<Song> DATE_ADDED = (a, b) -> Long.compare(b.dateAdded, a.dateAdded);
    public static final Comparator<Song> DURATION = (a, b) -> Integer.compare(a.duration, b.duration);
    public static final Comparator<Song> PATH = (a, b) -> TEXT.compare(a.path, b.path);

    public static final Comparator<Album> ALBUM_TITLE = (a, b) -> TEXT.compare(a.title, b.title);
    public static final Comparator<Album> ALBUM_ARTIST = (a, b) -> {
        int c = TEXT.compare(a.artist, b.artist);
        return c != 0 ? c : ALBUM_TITLE.compare(a, b);
    };
    public static final Comparator<Album> ALBUM_YEAR = (a, b) -> {
        int c = Integer.compare(a.year, b.year);
        return c != 0 ? c : ALBUM_TITLE.compare(a, b);
    };
    public static final Comparator<Artist> ARTIST_NAME = (a, b) -> TEXT.compare(a.name, b.name);
    public static final Comparator<Folder> FOLDER_NAME = (a, b) -> {
        int c = TEXT.compare(a.name, b.name);
        return c != 0 ? c : TEXT.compare(a.path, b.path);
    };
    public static final Comparator<Folder> FOLDER_PATH = (a, b) -> TEXT.compare(a.path, b.path);

    /** Returns a sorted copy; pass reversed=true for descending order. */
    public static <T> List<T> sorted(Collection<T> items, Comparator<? super T> by, boolean reversed) {
        ArrayList<T> out = new ArrayList<>(items);
        out.sort(reversed ? by.reversed() : by);
        return out;
    }
}
