package dev.player.library;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.HashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import dev.player.art.ArtFetcher;

/**
 * Loads album art at a given size on background threads, with an in-memory LRU cache.
 * The newest request runs first, so fast scrolling stays responsive.
 * Order: the song's own picture, then a cover image in its folder, then a cover downloaded earlier.
 * When there is none, the callback gets null at once, a download starts (see ArtFetcher), and the
 * same callback is called a second time with the cover if one is found.
 */
public final class ArtLoader {
    /**
     * Receives the art on the main thread; the bitmap is null if the song has no art.
     * May be called a second time, with a bitmap, when a cover is downloaded later.
     */
    public interface Callback { void onArt(Bitmap art); }

    /**
     * A callback for list rows. When too many loads wait (fast scrolling), the oldest of these are dropped and
     * get dropped() instead of art, so the row can ask again when it comes back into view.
     */
    public interface Droppable extends Callback { void dropped(); }

    /** Loads waiting beyond this are dropped, oldest first. Only loads whose callers are all Droppable go. */
    private static final int MAX_QUEUED = 32;

    private static ArtLoader instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache;
    private final dev.player.art.ArtStore shared;
    private final ThumbnailCache thumbnails;
    private final LruCache<String, Boolean> noEmbedded = new LruCache<>(4096);
    /** Key -> time until which it counts as missing (Long.MAX_VALUE = until clear()). */
    private final HashMap<String, Long> missing = new HashMap<>();         // guarded by itself
    private final HashMap<String, Load> pending = new HashMap<>(); // main thread only
    /** Callbacks that got null and wait for a download. Main thread only. */
    private final HashMap<String, ArrayList<Callback>> waitingOnline = new HashMap<>();
    private final ArtFetcher fetcher;
    private final ThreadPoolExecutor pool;

    private ArtLoader(Context c) {
        app = c.getApplicationContext();
        fetcher = ArtFetcher.get(app);
        shared = new dev.player.art.ArtStore(app);
        thumbnails = new ThumbnailCache(app.getCacheDir());
        int maxBytes = (int) Math.min(Runtime.getRuntime().maxMemory() / 6, 64L << 20);
        cache = new LruCache<String, Bitmap>(maxBytes) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getAllocationByteCount(); }
        };
        LinkedBlockingDeque<Runnable> lifo = new LinkedBlockingDeque<Runnable>() {
            @Override public boolean offer(Runnable r) {
                offerFirst(r);
                java.util.Iterator<Runnable> it = descendingIterator();
                while (size() > MAX_QUEUED && it.hasNext()) {
                    Runnable old = it.next();
                    if (old instanceof Load && !((Load) old).keep && remove(old)) ((Load) old).drop();
                }
                return true;
            }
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
        return knownMissing(key(s, size));
    }

    private boolean knownMissing(String k) {
        synchronized (missing) {
            Long until = missing.get(k);
            if (until == null) return false;
            if (System.currentTimeMillis() < until) return true;
            missing.remove(k);
            return false;
        }
    }

    private void markMissing(String k, long forMs) {
        long until = forMs == Long.MAX_VALUE ? Long.MAX_VALUE : System.currentTimeMillis() + forMs;
        synchronized (missing) { missing.put(k, until); }
    }

    /** Loads art in the background and calls back on the main thread (right away if cached). */
    public void load(Song s, int size, Callback cb) {
        String k = key(s, size);
        Bitmap hit = cache.get(k);
        if (hit != null || knownMissing(k)) { cb.onArt(hit); return; }
        ArrayList<Callback> waiting = waitingOnline.get(k);
        if (waiting != null) { waiting.add(cb); cb.onArt(null); return; }
        Load job = pending.get(k);
        if (job != null) { job.add(cb); return; }
        job = new Load(s, size, k);
        job.add(cb);
        pending.put(k, job);
        pool.execute(job);
    }

    /** One waiting art load and everyone who asked for it. */
    private final class Load implements Runnable {
        final Song s;
        final int size;
        final String k;
        final ArrayList<Callback> cbs = new ArrayList<>();   // main thread only
        /** Someone other than a list row asked: never drop this one. */
        volatile boolean keep;

        Load(Song s, int size, String k) { this.s = s; this.size = size; this.k = k; }

        void add(Callback cb) {
            cbs.add(cb);
            if (!(cb instanceof Droppable)) keep = true;
        }

        /** Taken out of the queue: tell the rows to ask again later. */
        void drop() {
            main.post(() -> {
                if (pending.get(k) != this) return;
                if (keep) { pool.execute(this); return; } // a keeper joined after the queue let it go
                pending.remove(k);
                for (Callback c : cbs) ((Droppable) c).dropped();
            });
        }

        @Override public void run() {
            Bitmap b = loadLocal(s, size);
            int plan = b != null ? ArtFetcher.PLAN_NO : fetcher.plan(s);
            if (b == null && plan == ArtFetcher.PLAN_NO) markMissing(k, Long.MAX_VALUE);
            if (b == null && plan == ArtFetcher.PLAN_LATER) markMissing(k, 2 * 60_000);
            main.post(() -> {
                if (pending.get(k) != this) return;
                pending.remove(k);
                for (Callback c : cbs) c.onArt(b);
                if (b == null && plan == ArtFetcher.PLAN_TRY) waitOnline(s, size, k, cbs);
            });
        }
    }

    /** Main thread: keeps the callbacks until the download ends, then calls them again if a cover came. */
    private void waitOnline(Song s, int size, String k, ArrayList<Callback> cbs) {
        ArrayList<Callback> waiting = waitingOnline.get(k);
        if (waiting != null) { waiting.addAll(cbs); return; }
        waitingOnline.put(k, new ArrayList<>(cbs));
        fetcher.fetch(s, outcome -> {
            ArrayList<Callback> list = waitingOnline.remove(k);
            if (outcome == ArtFetcher.NOT_FOUND) markMissing(k, Long.MAX_VALUE);
            else if (outcome == ArtFetcher.LATER) markMissing(k, ArtFetcher.RETRY_MS);
            if (outcome != ArtFetcher.FOUND || list == null) return;
            pool.execute(() -> {
                Bitmap b = loadNow(s, size);
                if (b != null) main.post(() -> { for (Callback c : list) c.onArt(b); });
            });
        });
    }

    /**
     * Loads art on the calling thread (not the main thread). Uses and fills the cache.
     * Does not download; returns a cover downloaded earlier.
     */
    public Bitmap loadNow(Song s, int size) {
        Bitmap b = loadLocal(s, size);
        if (b == null && !knownMissing(s, size) && fetcher.plan(s) == ArtFetcher.PLAN_NO) markMissing(key(s, size), Long.MAX_VALUE);
        return b;
    }

    /** Cache, else decode. Does not mark the song as missing. */
    private Bitmap loadLocal(Song s, int size) {
        String k = key(s, size);
        Bitmap b = cache.get(k);
        if (b != null || knownMissing(k)) return b;
        b = decode(s, size);
        if (b != null) cache.put(k, b);
        return b;
    }

    /** Forget in-memory artwork and folder lookups. Versioned thumbnails remain on disk. */
    public void clear() {
        cache.evictAll();
        noEmbedded.evictAll();
        synchronized (missing) { missing.clear(); }
        synchronized (folderCover) { folderCover.clear(); }
    }

    /** Art belongs to the song, never to the album group: many songs share one MediaStore album. */
    private static String key(Song s, int size) {
        return "s" + s.artKey + "@" + size;
    }

    private static final String[] COVER_NAMES = {"cover", "folder", "front", "albumart"};
    /** Folder path -> its cover image file, or "" when it has none. */
    private final HashMap<String, String> folderCover = new HashMap<>();

    public boolean acceptShared(Song s, byte[] image) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 1024 || bounds.outHeight > 1024
                || !"image/jpeg".equals(bounds.outMimeType)
                || BitmapFactory.decodeByteArray(image, 0, image.length) == null) return false;
        if (!shared.save(0, s.sharedKey(app), image)) return false;
        synchronized (missing) { missing.keySet().removeIf(k -> k.startsWith("s" + s.artKey + "@")); }
        return true;
    }

    /**
     * The song's own embedded picture, else a cover/folder/front/albumart image in its folder,
     * else a cover downloaded earlier, else null.
     */
    private Bitmap decode(Song s, int size) {
        boolean thumbnail = ThumbnailCache.supports(size) && !s.isExternal();
        if (noEmbedded.get(s.artKey) == null) {
            Bitmap b = thumbnail ? thumbnails.load(key(s, size), () -> embedded(s, size)) : embedded(s, size);
            if (b != null) return b;
        }
        String cover = coverFile(s.folder);
        File source = cover.isEmpty() ? fetcher.savedImage(s) : new File(cover);
        if (source == null) source = shared.image(0, s.sharedKey(app));
        if (source == null) return null;
        File image = source;
        String fk = "f" + source + "@" + size;
        Bitmap hit = cache.get(fk);
        if (hit != null) return hit;
        Bitmap b = thumbnail ? thumbnails.load(fk + ":" + source.length() + ":" + source.lastModified(),
                () -> decodeFile(image.getPath(), size)) : decodeFile(source.getPath(), size);
        if (b != null && !cover.isEmpty()) cache.put(fk, b);
        return b;
    }

    private Bitmap embedded(Song s, int size) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            if (s.isExternal() || s.path.isEmpty()) r.setDataSource(app, s.uri());
            else {
                try { r.setDataSource(s.path); } catch (RuntimeException e) { r.setDataSource(app, s.uri()); }
            }
            byte[] data = r.getEmbeddedPicture();
            if (data == null) {
                noEmbedded.put(s.artKey, true);
                return null;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample(o.outWidth, o.outHeight, size);
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** Path of the folder's cover image ("" if none); looked up once per folder. */
    private String coverFile(String folder) {
        synchronized (folderCover) {
            String c = folderCover.get(folder);
            if (c != null) return c;
        }
        String found = "";
        File[] files = null;
        try { files = new File(folder).listFiles(); } catch (SecurityException ignored) { }
        if (files != null) {
            outer:
            for (String want : COVER_NAMES) {
                for (File f : files) {
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    int dot = n.lastIndexOf('.');
                    if (dot <= 0) continue;
                    String base = n.substring(0, dot), ext = n.substring(dot + 1);
                    if (base.equals(want) && (ext.equals("jpg") || ext.equals("jpeg") || ext.equals("png")) && f.isFile()) {
                        found = f.getAbsolutePath();
                        break outer;
                    }
                }
            }
        }
        synchronized (folderCover) { folderCover.put(folder, found); }
        return found;
    }

    private static Bitmap decodeFile(String path, int size) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample(o.outWidth, o.outHeight, size);
            return BitmapFactory.decodeFile(path, o);
        } catch (Exception e) {
            return null;
        }
    }

    private static int sample(int w, int h, int size) {
        int sample = 1;
        while (Math.min(w, h) / (sample * 2) >= size) sample *= 2;
        return sample;
    }
}
