package dev.player.huddle;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.database.Cursor;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Puts a song (and its lyrics file) into the sharer's own folder in Music. */
final class SaveSong {

    private SaveSong() { }

    static String directory(String name) {
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{C}]", "_").trim()
                .replaceAll("^[. ]+|[. ]+$", "");
        if (safe.isEmpty()) safe = "Huddle";
        return "Music/" + safe.substring(0, Math.min(40, safe.length())) + "/";
    }

    static String folder(String directory) {
        return new File(Environment.getExternalStorageDirectory(), directory).getAbsolutePath();
    }

    // Verify the received file before publishing it in shared storage.
    private static boolean audio(File src) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(src.getAbsolutePath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) return true;
            }
        } catch (Exception ignored) {
        } finally { extractor.release(); }
        return false;
    }

    static boolean save(Context c, File src, String title, String artist, String directory) {
        if (!src.isFile() || src.length() == 0 || !audio(src)) return false;
        String ext = ext(src.getName());
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if ("opus".equals(ext)) mime = "audio/opus";
        if ("m4a".equals(ext)) mime = "audio/mp4";
        if (mime == null || !mime.startsWith("audio/")) return false;
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName(artist, title) + "." + ext);
        v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, directory);
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri music = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        // Also find earlier saves after a restart, including names Android numbered.
        try (Cursor cursor = c.getContentResolver().query(music,
                new String[]{ MediaStore.Audio.Media._ID },
                "relative_path LIKE ? AND _size=? AND (_display_name=? OR (title=? AND artist=?))",
                new String[]{ "Music/%", Long.toString(src.length()), fileName(artist, title) + "." + ext, title, artist }, null)) {
            if (cursor != null && cursor.moveToFirst()) return true;
        } catch (RuntimeException e) { Log.w("Huddle", "cannot check existing music", e); return false; }
        if (!copy(c, music, v, src)) return false;
        File lyrics = new File(src.getParentFile(), src.getName().replaceFirst("[.][^.]+$", ".lrc"));
        if (lyrics.isFile()) saveLyrics(c, lyrics, title, artist, directory);
        return true;
    }

    /** Lyrics file next to the song, same base name, so lyrics readers find it. */
    private static void saveLyrics(Context c, File lrc, String title, String artist, String directory) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(artist, title) + ".lrc");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, directory);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        copy(c, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v, lrc);
    }

    private static boolean copy(Context c, Uri collection, ContentValues v, File src) {
        ContentResolver cr = c.getContentResolver();
        Uri dest = null;
        try {
            dest = cr.insert(collection, v);
            if (dest == null) return false;
            try (InputStream in = new FileInputStream(src); OutputStream out = cr.openOutputStream(dest)) {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(dest, done, null, null) != 1) throw new java.io.IOException("Could not publish song");
            return true;
        } catch (Exception e) {
            Log.w("Huddle", "save failed", e);
            if (dest != null) try { cr.delete(dest, null, null); } catch (Exception ignored) { }
            return false;
        }
    }

    private static String fileName(String artist, String title) {
        String n = (artist == null || artist.startsWith("Unknown") ? "" : artist + " - ") + title;
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    private static String ext(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase() : "mp3";
    }
}
