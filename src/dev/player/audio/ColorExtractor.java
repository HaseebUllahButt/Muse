package dev.player.audio;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Picks now-playing colours from album art, off the main thread, with a small memory cache.
 *
 * <pre>
 * colors.request(songId, art, (id, c) -> { if (id.equals(currentId)) animateTo(c); });
 * </pre>
 *
 * Every request gets exactly one callback on the main thread. The caller must not recycle the
 * bitmap until the callback arrives.
 */
public final class ColorExtractor {

    public interface Callback {
        /** Called on the main thread. {@code id} is the id passed to {@link #request}. */
        void onColors(String id, Colors colors);
    }

    private static final int SAMPLE_SIZE = 64;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Colors> cache = new LruCache<>(48);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        }, "color-extractor");
        t.setDaemon(true);
        return t;
    });

    /** Cached colours for this id, or null. Safe on any thread. */
    public Colors peek(String id) {
        return id == null ? null : cache.get(id);
    }

    /**
     * Works out colours for {@code art} and calls back on the main thread. A null bitmap gives
     * {@link Colors#FALLBACK} (not cached, so real art can replace it later).
     */
    public void request(final String id, final Bitmap art, final Callback callback) {
        if (callback == null) throw new IllegalArgumentException("callback == null");
        Colors hit = peek(id);
        if (hit != null || art == null) {
            final Colors c = hit != null ? hit : Colors.FALLBACK;
            main.post(() -> callback.onColors(id, c));
            return;
        }
        try {
            worker.execute(() -> {
                final Colors c = extract(art);
                if (id != null) cache.put(id, c);
                main.post(() -> callback.onColors(id, c));
            });
        } catch (RejectedExecutionException e) {
            main.post(() -> callback.onColors(id, Colors.FALLBACK)); // after shutdown()
        }
    }

    /** Blocking version. Call it off the main thread. Never throws; falls back on any problem. */
    public static Colors extract(Bitmap art) {
        if (art == null || art.isRecycled()) return Colors.FALLBACK;
        Bitmap src = art, small = null;
        try {
            if (art.getConfig() == Bitmap.Config.HARDWARE) {
                src = art.copy(Bitmap.Config.ARGB_8888, false); // hardware bitmaps cannot be read
                if (src == null) return Colors.FALLBACK;
            }
            int w = src.getWidth(), h = src.getHeight();
            if (w <= 0 || h <= 0) return Colors.FALLBACK;
            int sw = w >= h ? SAMPLE_SIZE : Math.max(1, Math.round(SAMPLE_SIZE * (float) w / h));
            int sh = h >= w ? SAMPLE_SIZE : Math.max(1, Math.round(SAMPLE_SIZE * (float) h / w));
            small = Bitmap.createScaledBitmap(src, sw, sh, true);
            int[] px = new int[sw * sh];
            small.getPixels(px, 0, sw, 0, 0, sw, sh);
            return ColorMath.extract(px);
        } catch (RuntimeException | OutOfMemoryError e) {
            return Colors.FALLBACK;
        } finally {
            if (small != null && small != src && small != art) small.recycle();
            if (src != art && src != null) src.recycle();
        }
    }

    public void clearCache() {
        cache.evictAll();
    }

    /** Stops the worker. Later requests get the fallback colours. */
    public void shutdown() {
        worker.shutdownNow();
    }
}
