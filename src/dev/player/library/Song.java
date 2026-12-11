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
    /** File size in bytes, bit rate in bits per second (0 if unknown) and MIME type ("" if unknown). */
    public final long size;
    public final int bitrate;
    public final String mime;
    /** Folded (lower-case, no accents) sort keys for title, artist, album and file name. */
    public final String titleKey, artistKey, albumKey, fileKey;

    Song(long id, String title, String artist, String album, String albumArtist, String genre,
         int duration, int trackRaw, int year, long dateAdded, String path, long albumId, long artistId,
         long size, int bitrate, String mime) {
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
        this.size = size;
        this.bitrate = bitrate;
        this.mime = mime == null ? "" : mime;
        this.titleKey = Text.fold(this.title);
        this.artistKey = Text.fold(this.artist);
        this.albumKey = Text.fold(this.album);
        this.fileKey = Text.fold(file);
    }

    /** Upper-case file extension ("MP3", "FLAC"), or "" when there is none. */
    public String format() {
        int dot = path.lastIndexOf('.');
        return dot >= 0 && dot > path.lastIndexOf('/') && dot < path.length() - 1
                ? path.substring(dot + 1).toUpperCase(java.util.Locale.ROOT) : "";
    }

    /** Content URI used to open this song. */
    public Uri uri() {
        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
    }

    /** File name without folder. */
    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    @Override public String toString() { return artist + " - " + title; }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
    private static boolean unknown(String s) { return blank(s) || "<unknown>".equals(s); }
}
