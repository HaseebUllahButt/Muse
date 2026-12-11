package dev.player.huddle;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Puts a song (and its lyrics file) into Music/Huddle so it shows in the library. No permission needed. */
final class SaveSong {
    private static final String DIR = "Music/" + Huddle.NAME + "/";

    private SaveSong() { }

    static boolean save(Context c, File src, String title, String artist, String album) {
        String ext = ext(src.getName());
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime == null || !mime.startsWith("audio/")) mime = "audio/" + ext;
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName(artist, title) + "." + ext);
        v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, DIR);
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        return copy(c, MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v, src);
    }

    /** Lyrics file next to the song, same base name, so lyrics readers find it. */
    static void saveLyrics(Context c, File lrc, String title, String artist) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(artist, title) + ".lrc");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, DIR);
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
            cr.update(dest, done, null, null);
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
