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
        String base = file.lastIndexOf('.') > 0 ? file.substring(0, file.lastIndexOf('.')) : file;
        String t = blank(title) ? base : title;
        String a = artist;
        String[] named = SongName.parse(base);
        if (named != null) {
            t = named[0];
            a = named[1];
        } else if (t.equals(base) || (t.indexOf('_') >= 0 && t.indexOf(' ') < 0)) {
            // Untagged file: make the file name readable ("Some_Song___Singer(256k)" -> "Some Song", "Singer").
            t = t.replaceAll("_{2,}", " - ").replace('_', ' ')
                 .replaceAll("[(\\[]\\s*\\d{2,4}\\s*k(bps)?\\s*[)\\]]", "")
                 .replaceAll("^\\d{1,3}\\s*[-.]\\s+", "")
                 .replaceAll("\\s{2,}", " ").trim();
            int dash = t.indexOf(" - ");
            if (unknown(a) && dash > 0 && dash < t.length() - 3) {
                String left = t.substring(0, dash).trim(), right = t.substring(dash + 3).trim();
                // Pick the side that looks like the artist: the shorter one when the name had "___" (title first).
                boolean titleFirst = (title == null || title.equals(base)) && base.contains("___");
                t = titleFirst ? left : right;
                a = titleFirst ? right : left;
            }
            if (t.isEmpty()) t = base;
        }
        this.title = t;
        this.artist = unknown(a) ? "Unknown artist" : a;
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

    /** Set only for songs that are not in MediaStore (for example a song shared by another phone). */
    private Uri fileUri;

    /** Content URI used to open this song. */
    public Uri uri() {
        if (fileUri != null) return fileUri;
        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
    }

    /** A song from a plain file outside the library. id must be negative and unique. */
    public static Song external(long id, java.io.File f, String title, String artist, String album, int durationMs) {
        Song s = new Song(id, title, artist, album, null, null, durationMs, 0, 0, 0, f.getAbsolutePath(), 0, 0,
                f.length(), 0, "");
        s.fileUri = Uri.fromFile(f);
        return s;
    }

    /** True for songs made by external(). */
    public boolean isExternal() { return fileUri != null; }

    /** File name without folder. */
    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    public String label() { return SongName.label(title, artist); }

    @Override public String toString() { return label(); }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
    private static boolean unknown(String s) { return blank(s) || "<unknown>".equals(s); }
}
