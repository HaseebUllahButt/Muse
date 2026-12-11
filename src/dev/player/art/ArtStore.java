package dev.player.art;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Downloaded covers on disk, in the app's own files folder (never next to the music).
 * One file per song, named from its id and path. A small "none" file remembers "nothing found" for 14 days.
 */
public final class ArtStore {
    private static final long NONE_TTL_MS = 14L * 24 * 3600 * 1000;

    private final File dir;

    public ArtStore(Context c) {
        dir = new File(c.getApplicationContext().getFilesDir(), "online-art");
    }

    /** The saved cover for this song, or null. */
    public File image(long id, String path) {
        File f = new File(dir, name(id, path) + ".img");
        return f.isFile() && f.length() > 0 ? f : null;
    }

    /** True when a lookup in the last 14 days found nothing. */
    public boolean recentlyNotFound(long id, String path) {
        File f = new File(dir, name(id, path) + ".none");
        if (!f.isFile()) return false;
        if (System.currentTimeMillis() - f.lastModified() < NONE_TTL_MS) return true;
        f.delete();
        return false;
    }

    /** Saves a downloaded cover. Returns false if it could not be written. */
    public boolean save(long id, String path, byte[] image) {
        String n = name(id, path);
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        File tmp = new File(dir, n + ".tmp"), out = new File(dir, n + ".img");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(image);
            o.getFD().sync();
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
        new File(dir, n + ".none").delete();
        return tmp.renameTo(out);
    }

    /** Remembers that nothing was found. */
    public void markNotFound(long id, String path) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File f = new File(dir, name(id, path) + ".none");
        try {
            if (!f.createNewFile()) f.setLastModified(System.currentTimeMillis());
        } catch (Exception ignored) { }
    }

    private static String name(long id, String path) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest((id + "\n" + (path == null ? "" : path)).getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", h[i] & 0xff));
            return b.toString();
        } catch (Exception e) {
            return "s" + id;
        }
    }
}
