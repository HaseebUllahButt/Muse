package dev.player.library;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Ready-made comparators and a helper to sort a copy of a list. Text sorts use folded keys (no case, no accents) in
 * letter-bar order: digits, A-Z, then everything else, so the fast-scroll letters always line up.
 */
public final class Sort {
    private Sort() {}

    public static final Comparator<Song> TITLE = (a, b) -> {
        int c = Text.compareKeys(a.titleKey, b.titleKey);
        return c != 0 ? c : Long.compare(a.id, b.id);
    };
    public static final Comparator<Song> ARTIST = (a, b) -> {
        int c = Text.compareKeys(a.artistKey, b.artistKey);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    /** Disc, then track, then title: the natural order inside an album. */
    public static final Comparator<Song> TRACK = (a, b) -> {
        int c = Integer.compare(a.disc, b.disc);
        if (c == 0) c = Integer.compare(a.track, b.track);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    public static final Comparator<Song> ALBUM = (a, b) -> {
        int c = Text.compareKeys(a.albumKey, b.albumKey);
        if (c == 0) c = Long.compare(a.albumId, b.albumId);
        return c != 0 ? c : TRACK.compare(a, b);
    };
    public static final Comparator<Song> YEAR = (a, b) -> {
        int c = Integer.compare(a.year, b.year);
        return c != 0 ? c : ALBUM.compare(a, b);
    };
    /** Huddle saves one song at a time. Media IDs preserve the order within the same second. */
    public static final Comparator<Song> RECEIVED = Comparator.comparingLong((Song s) -> s.dateAdded)
            .thenComparingLong(s -> s.id);

    /** Newest first. */
    public static final Comparator<Song> DATE_ADDED = (a, b) -> {
        int c = Long.compare(b.dateAdded, a.dateAdded);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    public static final Comparator<Song> DURATION = (a, b) -> {
        int c = Integer.compare(a.duration, b.duration);
        return c != 0 ? c : TITLE.compare(a, b);
    };
    public static final Comparator<Song> PATH = (a, b) -> {
        int c = Text.compareKeys(a.fileKey, b.fileKey);
        return c != 0 ? c : a.path.compareTo(b.path);
    };

    public static final Comparator<Album> ALBUM_TITLE = (a, b) -> {
        int c = Text.compareKeys(a.key, b.key);
        return c != 0 ? c : Long.compare(a.id, b.id);
    };
    public static final Comparator<Album> ALBUM_ARTIST = (a, b) -> {
        int c = Text.compareKeys(a.artistKey, b.artistKey);
        return c != 0 ? c : ALBUM_TITLE.compare(a, b);
    };
    public static final Comparator<Album> ALBUM_YEAR = (a, b) -> {
        int c = Integer.compare(a.year, b.year);
        return c != 0 ? c : ALBUM_TITLE.compare(a, b);
    };
    public static final Comparator<Artist> ARTIST_NAME = (a, b) -> Text.compareKeys(a.key, b.key);
    public static final Comparator<Folder> FOLDER_NAME = (a, b) -> {
        int c = Text.compareKeys(Text.fold(a.name), Text.fold(b.name));
        return c != 0 ? c : a.path.compareTo(b.path);
    };
    public static final Comparator<Folder> FOLDER_PATH = (a, b) -> a.path.compareToIgnoreCase(b.path);

    // ---- sort choices for menus ----

    /** Song sort choices, in menu order. */
    public static final int BY_TITLE = 0, BY_ARTIST = 1, BY_ALBUM = 2, BY_YEAR = 3, BY_DATE_ADDED = 4,
            BY_DURATION = 5, BY_TRACK = 6, BY_PLAY_COUNT = 7, BY_FILE_NAME = 8, BY_SONG_COUNT = 9;
    /** Menu labels for the BY_ values. */
    public static final String[] LABELS = {"Title", "Artist", "Album", "Year", "Date added", "Duration",
            "Track number", "Play count", "File name", "Number of songs"};

    /** Comparator for songs; play count needs stats (may be null for the others). */
    public static Comparator<Song> songs(int by, Stats stats) {
        switch (by) {
            case BY_ARTIST: return ARTIST;
            case BY_ALBUM: return ALBUM;
            case BY_YEAR: return YEAR;
            case BY_DATE_ADDED: return DATE_ADDED;
            case BY_DURATION: return DURATION;
            case BY_TRACK: return (a, b) -> {
                int c = Integer.compare(a.disc * 1000 + a.track, b.disc * 1000 + b.track);
                return c != 0 ? c : TITLE.compare(a, b);
            };
            case BY_PLAY_COUNT: return (a, b) -> {
                int c = Integer.compare(stats.count(b.id), stats.count(a.id));
                return c != 0 ? c : TITLE.compare(a, b);
            };
            case BY_FILE_NAME: return PATH;
            default: return TITLE;
        }
    }

    /** Comparator for albums (title, artist, year, date added, play count, song count). */
    public static Comparator<Album> albums(int by, Stats stats) {
        switch (by) {
            case BY_ARTIST: return ALBUM_ARTIST;
            case BY_YEAR: return ALBUM_YEAR;
            case BY_DATE_ADDED: return (a, b) -> {
                int c = Long.compare(b.dateAdded, a.dateAdded);
                return c != 0 ? c : ALBUM_TITLE.compare(a, b);
            };
            case BY_DURATION: return (a, b) -> {
                int c = Long.compare(a.duration, b.duration);
                return c != 0 ? c : ALBUM_TITLE.compare(a, b);
            };
            case BY_PLAY_COUNT: return (a, b) -> {
                int c = Integer.compare(plays(stats, b.songs), plays(stats, a.songs));
                return c != 0 ? c : ALBUM_TITLE.compare(a, b);
            };
            case BY_SONG_COUNT: return (a, b) -> {
                int c = Integer.compare(b.songs.size(), a.songs.size());
                return c != 0 ? c : ALBUM_TITLE.compare(a, b);
            };
            default: return ALBUM_TITLE;
        }
    }

    /** Total plays of a list of songs. */
    public static int plays(Stats stats, List<Song> songs) {
        int n = 0;
        for (Song s : songs) n += stats.count(s.id);
        return n;
    }

    /** Returns a sorted copy; pass reversed=true for descending order. */
    public static <T> List<T> sorted(Collection<T> items, Comparator<? super T> by, boolean reversed) {
        ArrayList<T> out = new ArrayList<>(items);
        out.sort(reversed ? by.reversed() : by);
        return out;
    }
}
