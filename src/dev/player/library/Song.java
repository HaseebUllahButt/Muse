package dev.player.library;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

/** One audio file from MediaStore. Fields are read-only. */
public final class Song {
    public final long id, albumId, artistId;
    public final String title, artist, album, albumArtist, genre;
    /** Full file path and its parent folder path. */
    public final String path, folder;
    /** Length in milliseconds. */
    public final int duration;
    /** Disc and track number (0 if unknown). */
    public final int disc, track;
    public final int year;
    /** Date added, seconds since epoch. */
    public final long dateAdded;

    Song(long id, String title, String artist, String album, String albumArtist, String genre,
         int duration, int trackRaw, int year, long dateAdded, String path, long albumId, long artistId) {
        this.id = id;
        this.path = path == null ? "" : path;
        int slash = this.path.lastIndexOf('/');
        this.folder = slash > 0 ? this.path.substring(0, slash) : "/";
        String file = slash >= 0 ? this.path.substring(slash + 1) : this.path;
        this.title = blank(title) ? file : title;
        this.artist = unknown(artist) ? "Unknown artist" : artist;
        this.album = unknown(album) ? "Unknown album" : album;
        this.albumArtist = unknown(albumArtist) ? this.artist : albumArtist;
        this.genre = blank(genre) ? "" : genre;
        this.duration = duration;
        this.disc = trackRaw / 1000;
        this.track = trackRaw % 1000;
        this.year = year;
        this.dateAdded = dateAdded;
        this.albumId = albumId;
        this.artistId = artistId;
    }

    /** Set only for songs that are not in MediaStore (for example a song shared by another phone). */
    private Uri fileUri;

    /** Content URI used to open this song. */
    public Uri uri() {
        if (fileUri != null) return fileUri;
        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
    }

    /** A song from a plain file outside the library. id must be negative and unique. */
    public static Song external(long id, java.io.File f, String title, String artist, String album, int durationMs) {
        Song s = new Song(id, title, artist, album, null, null, durationMs, 0, 0, 0, f.getAbsolutePath(), 0, 0);
        s.fileUri = Uri.fromFile(f);
        return s;
    }

    /** True for songs made by external(). */
    public boolean isExternal() { return fileUri != null; }

    /** File name without folder. */
    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    @Override public String toString() { return artist + " - " + title; }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
    private static boolean unknown(String s) { return blank(s) || "<unknown>".equals(s); }
}
