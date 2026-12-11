package dev.player.library;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Loads album art at a given size on background threads, with an in-memory LRU cache.
 * The newest request runs first, so fast scrolling stays responsive.
 */
public final class ArtLoader {
    /** Receives the art on the main thread; the bitmap is null if the song has no art. */
    public interface Callback { void onArt(Bitmap art); }

    private static ArtLoader instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache;
    private final HashSet<String> missing = new HashSet<>();               // guarded by itself
    private final HashMap<String, ArrayList<Callback>> pending = new HashMap<>(); // main thread only
    private final ThreadPoolExecutor pool;

    private ArtLoader(Context c) {
        app = c.getApplicationContext();
        int maxBytes = (int) Math.min(Runtime.getRuntime().maxMemory() / 6, 64L << 20);
        cache = new LruCache<String, Bitmap>(maxBytes) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getAllocationByteCount(); }
        };
        LinkedBlockingDeque<Runnable> lifo = new LinkedBlockingDeque<Runnable>() {
            @Override public boolean offer(Runnable r) { return offerFirst(r); }
        };
        pool = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS, lifo, r -> {
            Thread t = new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            }, "art-loader");
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
    }

    /** The shared loader. */
    public static synchronized ArtLoader get(Context c) {
        if (instance == null) instance = new ArtLoader(c);
        return instance;
    }

    /** Cached art for this song and size, or null if not loaded yet. */
    public Bitmap getCached(Song s, int size) { return cache.get(key(s, size)); }

    /** True if a past load found no art for this song and size. */
    public boolean knownMissing(Song s, int size) {
        synchronized (missing) { return missing.contains(key(s, size)); }
    }

    /** Loads art in the background and calls back on the main thread (right away if cached). */
    public void load(Song s, int size, Callback cb) {
        String k = key(s, size);
        Bitmap hit = cache.get(k);
        if (hit != null || knownMissing(s, size)) { cb.onArt(hit); return; }
        ArrayList<Callback> list = pending.get(k);
        if (list != null) { list.add(cb); return; }
        list = new ArrayList<>();
        list.add(cb);
        pending.put(k, list);
        pool.execute(() -> {
            Bitmap b = loadNow(s, size);
            main.post(() -> {
                ArrayList<Callback> cbs = pending.remove(k);
                if (cbs != null) for (Callback c : cbs) c.onArt(b);
            });
        });
    }

    /** Loads art on the calling thread (not the main thread). Uses and fills the cache. */
    public Bitmap loadNow(Song s, int size) {
        String k = key(s, size);
        Bitmap b = cache.get(k);
        if (b != null || knownMissing(s, size)) return b;
        b = decode(s, size);
        if (b != null) cache.put(k, b);
        else synchronized (missing) { missing.add(k); }
        return b;
    }

    /** Drops all cached art (for example after a library rescan). */
    public void clear() {
        cache.evictAll();
        synchronized (missing) { missing.clear(); }
    }

    private static String key(Song s, int size) {
        return (s.albumId > 0 ? "a" + s.albumId : "s" + s.id) + "@" + size;
    }

    private Bitmap decode(Song s, int size) {
        ContentResolver cr = app.getContentResolver();
        Size want = new Size(size, size);
        try {
            return cr.loadThumbnail(ContentUris.withAppendedId(
                    MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, s.albumId), want, null);
        } catch (Exception ignored) { }
        try {
            return cr.loadThumbnail(s.uri(), want, null);
        } catch (Exception ignored) { }
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(app, s.uri());
            byte[] data = r.getEmbeddedPicture();
            if (data == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= size) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }
}
