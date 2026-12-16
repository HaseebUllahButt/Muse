package dev.player.library;

import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

/** Runs on the library worker for new music inside the selected folders. */
final class SongRename {
    private SongRename() {}

    static long since(Context c) {
        // Android 10 cannot rename through the media list, so new songs keep their names there.
        if (!dev.player.Compat.R || !Environment.isExternalStorageManager()) return Long.MAX_VALUE;
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).firstInstallTime / 1000;
        } catch (PackageManager.NameNotFoundException e) {
            return Long.MAX_VALUE;
        }
    }

    /** Songs in the saved play queue (the one playing is always in it). Player keeps it in "player" / "original". */
    static Set<Long> queued(Context c) {
        HashSet<Long> ids = new HashSet<>();
        String list = c.getSharedPreferences("player", Context.MODE_PRIVATE).getString("original", "");
        for (String id : list.split(",")) {
            try { if (!id.isEmpty()) ids.add(Long.parseLong(id)); } catch (NumberFormatException ignored) { }
        }
        return ids;
    }

    /** Only rename songs with real tags that are not queued or playing. */
    static boolean allowed(Song song, String tagTitle, String tagArtist, Set<Long> queued) {
        String file = song.fileName();
        int dot = file.lastIndexOf('.');
        return !queued.contains(song.id) && SongName.fromTags(dot > 0 ? file.substring(0, dot) : file, tagTitle, tagArtist);
    }

    /** Keep Android's media ID so playlists and the playback queue still point to the same song. */
    static String apply(Context c, Song song, String volume) {
        String name = SongName.newFileName(song.fileName(), song.title, song.artist);
        if (name == null || song.size <= 0 || volume == null) return song.path;
        File source = new File(song.path), dest = new File(song.folder, name);
        File oldLyrics = null, newLyrics = null;
        boolean movedLyrics = false, renamed = false;
        try {
            if (!source.isFile() || source.length() != song.size || dest.exists()) return song.path;
            String base = song.path.substring(0, song.path.lastIndexOf('.'));
            String next = new File(song.folder, name.substring(0, name.lastIndexOf('.'))).getPath();
            for (String ext : new String[]{".lrc", ".LRC", ".Lrc"}) {
                File old = new File(base + ext);
                if (new File(next + ext).exists()) return song.path;
                if (old.isFile() && oldLyrics == null) {
                    oldLyrics = old;
                    newLyrics = new File(next + ext);
                }
            }
            if (oldLyrics != null) {
                Files.move(oldLyrics.toPath(), newLyrics.toPath());
                movedLyrics = true;
            }
            Uri uri = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), song.id);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            renamed = c.getContentResolver().update(uri, values, MediaStore.MediaColumns.DATA + " = ?",
                    new String[]{song.path}) == 1;
            if (renamed) return dest.getPath();
        } catch (IOException | RuntimeException e) {
            Log.w("Library", "Cannot rename song " + song.id, e);
        } finally {
            if (movedLyrics && !renamed) {
                try { Files.move(newLyrics.toPath(), oldLyrics.toPath()); }
                catch (IOException | RuntimeException e) { Log.w("Library", "Cannot restore lyrics for " + song.id, e); }
            }
        }
        return song.path;
    }
}
