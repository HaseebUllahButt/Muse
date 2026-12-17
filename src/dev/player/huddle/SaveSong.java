package dev.player.huddle;

import dev.player.library.SongName;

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

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Puts a song (and its lyrics file) into the sharer's own folder in Music. */
final class SaveSong {

    private SaveSong() { }

    static String directory(Context c, String name, String tag) {
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{C}]", "_").trim()
                .replaceAll("^[. ]+|[. ]+$", "");
        if (safe.isEmpty()) safe = "Huddle";
        String base = safe.substring(0, Math.min(40, safe.length()));
        return "Music/" + dev.player.library.MusicFolders.senderFolder(c, base, tag) + "/";
    }

    static String groupDirectory(Context c, String title, String key) {
        var paths = c.getSharedPreferences("huddle_paths", Context.MODE_PRIVATE);
        String master = paths.getString("id:" + key, null);
        if (master == null) {
            String safe = title.replaceAll("[\\\\/:*?\"<>|\\p{C}]", "_").trim().replaceAll("^[. ]+|[. ]+$", "");
            if (safe.isEmpty()) safe = "Huddle";
            String base = safe.substring(0, safe.offsetByCodePoints(0, Math.min(56, safe.codePointCount(0, safe.length()))));
            master = dev.player.library.SharedSender.directory(base, key, k -> paths.getString("name:" + k, null));
            paths.edit().putString("id:" + key, master)
                    .putString("name:" + dev.player.library.SharedSender.key(master), key).apply();
        }
        return "Music/Huddles/" + master + "/";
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

    static long save(Context c, File src, String title, String artist, String directory) {
        if (!dev.player.huddle.core.OpusFile.hasHeader(src) || !audio(src)) return -1;
        if (android.os.Build.VERSION.SDK_INT < 29) return saveLegacy(c, src, title, artist, directory);
        String ext = "opus";
        String mime = "audio/opus";
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, SongName.fileName(title, artist) + "." + ext);
        v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, directory);
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri music = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        // Also find earlier saves after a restart, including names Android numbered.
        try (Cursor cursor = c.getContentResolver().query(music,
                new String[]{ MediaStore.Audio.Media._ID },
                "relative_path LIKE ? AND _size=? AND (_display_name=? OR (title=? AND artist=?))",
                new String[]{ "Music/%", Long.toString(src.length()), SongName.fileName(title, artist) + "." + ext, title, artist }, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getLong(0);
        } catch (RuntimeException e) { Log.w("Huddle", "cannot check existing music", e); return -1; }
        Uri stored = copy(c, music, v, src);
        if (stored == null) return -1;
        File lyrics = new File(src.getParentFile(), src.getName().replaceFirst("[.][^.]+$", ".lrc"));
        if (lyrics.isFile()) saveLyrics(c, lyrics, title, artist, directory);
        return android.content.ContentUris.parseId(stored);
    }

    /** Before Android 10 the media scanner indexes completed files in shared storage. */
    private static long saveLegacy(Context c, File src, String title, String artist, String directory) {
        try {
            File dir = new File(folder(directory)).getCanonicalFile();
            File music = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).getCanonicalFile();
            if (!dir.toPath().startsWith(music.toPath()) || (!dir.isDirectory() && !dir.mkdirs())) return -1;
            String name = SongName.fileName(title, artist);
            File song = new File(dir, name + ".ogg");
            for (int n = 1; song.exists() && song.length() != src.length(); n++)
                song = new File(dir, name + " (" + n + ").ogg");
            if (!song.exists()) {
                java.nio.file.Files.copy(src.toPath(), song.toPath());
                File lyrics = new File(src.getParentFile(), src.getName().replaceFirst("[.][^.]+$", ".lrc"));
                File sidecar = new File(dir, song.getName().replaceFirst("[.]ogg$", ".lrc"));
                if (lyrics.isFile() && !sidecar.exists()) {
                    try { java.nio.file.Files.copy(lyrics.toPath(), sidecar.toPath()); }
                    catch (java.io.IOException e) { Log.w("Huddle", "Could not save lyrics", e); }
                }
            }
            var result = new java.util.concurrent.CompletableFuture<Uri>();
            android.media.MediaScannerConnection.scanFile(c, new String[]{song.getPath()}, new String[]{"audio/ogg"},
                    (path, uri) -> result.complete(uri));
            Uri stored = result.get(10, java.util.concurrent.TimeUnit.SECONDS);
            return stored == null ? -1 : android.content.ContentUris.parseId(stored);
        } catch (Exception e) {
            Log.w("Huddle", "Could not save music", e);
            return -1;
        }
    }

    /** Lyrics file next to the song, same base name, so lyrics readers find it. */
    @android.annotation.TargetApi(29)
    private static void saveLyrics(Context c, File lrc, String title, String artist, String directory) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, SongName.fileName(title, artist) + ".lrc");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, directory);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        copy(c, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v, lrc);
    }

    private static Uri copy(Context c, Uri collection, ContentValues v, File src) {
        ContentResolver cr = c.getContentResolver();
        Uri dest = null;
        try {
            dest = cr.insert(collection, v);
            if (dest == null) return null;
            try (InputStream in = new FileInputStream(src); OutputStream out = cr.openOutputStream(dest)) {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(dest, done, null, null) != 1) throw new java.io.IOException("Could not publish song");
            return dest;
        } catch (Exception e) {
            Log.w("Huddle", "save failed", e);
            if (dest != null) try { cr.delete(dest, null, null); } catch (Exception ignored) { }
            return null;
        }
    }
}
