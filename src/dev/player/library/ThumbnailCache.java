package dev.player.library;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Process;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Lossless copies of decoded thumbnails. Only the art workers read these files. */
final class ThumbnailCache {
    private static final int MAX_SIZE = 256;
    private static final long BUDGET = 96L << 20;
    private final File dir;
    // Keep scrolling and playback ahead of compression. Drop old writes during a fast fling.
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), task -> new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "thumbnail-writer"), new ThreadPoolExecutor.DiscardOldestPolicy());
    private int writes;

    ThumbnailCache(File cacheDir) {
        dir = new File(cacheDir, "thumbnails");
    }

    static boolean supports(int size) { return size <= MAX_SIZE; }

    Bitmap load(String key, Supplier<Bitmap> decode) {
        File file = new File(dir, UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + ".png");
        if (file.isFile()) {
            Bitmap hit = BitmapFactory.decodeFile(file.getPath());
            if (hit != null) {
                long now = System.currentTimeMillis();
                if (now - file.lastModified() > 3_600_000) file.setLastModified(now);
                return hit;
            }
            file.delete();
        }
        Bitmap image = decode.get();
        if (image != null) save(file, image);
        return image;
    }

    private void save(File file, Bitmap image) {
        // Keep wide-gamut art and unusually large bitmaps on the original decode path.
        if (image.getConfig() != Bitmap.Config.ARGB_8888 || image.getColorSpace() == null
                || !image.getColorSpace().isSrgb()
                || image.getByteCount() > (1 << 20)) return;
        writer.execute(() -> {
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, "writing.tmp");
            try {
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) return;
                }
                if (tmp.renameTo(file) && writes++ % 32 == 0) trim();
            } catch (IOException | RuntimeException ignored) {
                // A full or cleared cache must not prevent the original image from loading.
            } finally {
                tmp.delete();
            }
        });
    }

    private void trim() {
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= BUDGET) return;
        // Read timestamps once. A hit can change the file time while we sort.
        class Entry {
            final File file;
            final long used;
            Entry(File f) { file = f; used = f.lastModified(); }
        }
        ArrayList<Entry> entries = new ArrayList<>(files.length);
        for (File f : files) entries.add(new Entry(f));
        entries.sort(Comparator.comparingLong(e -> e.used));
        for (Entry e : entries) {
            long bytes = e.file.length();
            if (e.file.delete()) total -= bytes;
            if (total <= BUDGET * 9 / 10) break;
        }
    }
}
