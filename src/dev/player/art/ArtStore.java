package dev.player.art;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Downloaded covers on disk, in the app's own files folder (never next to the music).
 * One file per song, named from its id and path. A small "none" file remembers "nothing found" for 14 days.
 */
public final class ArtStore {
    private static final long NONE_TTL_MS = 14L * 24 * 3600 * 1000;
    /** Oldest covers go first once the folder is bigger than this. */
    private static final long BUDGET = 64L << 20;

    private final File dir;
    private final AtomicInteger writes = new AtomicInteger();

    public ArtStore(Context c) {
        dir = new File(c.getApplicationContext().getFilesDir(), "online-art");
    }

    /** The saved cover for this song, or null. */
    public File image(long id, String path) {
        File f = new File(dir, name(id, path) + ".img");
        if (!f.isFile() || f.length() <= 0) return null;
        // Mark it as used, so trimming keeps covers that are still shown.
        long now = System.currentTimeMillis();
        if (now - f.lastModified() > 3_600_000) f.setLastModified(now);
        return f;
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
        boolean ok = tmp.renameTo(out);
        if (ok && writes.getAndIncrement() % 32 == 0) trim();
        return ok;
    }

    /** Same rule as ThumbnailCache.trim(): delete the least recently used files until well under the budget. */
    private synchronized void trim() {
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= BUDGET) return;
        class Entry {
            final File file;
            final long used;
            Entry(File f) { file = f; used = f.lastModified(); }
        }
        ArrayList<Entry> entries = new ArrayList<>(files.length);
        for (File f : files) if (!f.getName().endsWith(".tmp")) entries.add(new Entry(f)); // another download may be writing
        entries.sort(Comparator.comparingLong(e -> e.used));
        for (Entry e : entries) {
            long bytes = e.file.length();
            if (e.file.delete()) total -= bytes;
            if (total <= BUDGET * 9 / 10) break;
        }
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
