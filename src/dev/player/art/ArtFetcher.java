package dev.player.art;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import dev.player.Prefs;
import dev.player.library.Song;

/**
 * Downloads missing covers on Wi-Fi only, two at a time, newest request first. Old requests that pile up while the user
 * scrolls fast are dropped (they come back if the song is shown again). One download per song.
 */
public final class ArtFetcher {
    private static final String TAG = "ArtFetcher";

    /** What to do for a song with no local art. */
    public static final int PLAN_NO = 0, PLAN_LATER = 1, PLAN_TRY = 2;
    /** How a download ended. */
    public static final int FOUND = 0, NOT_FOUND = 1, LATER = 2, DROPPED = 3;

    /** Called on the main thread when a download ends. */
    public interface Done { void done(int outcome); }

    /** Wait this long before asking again for a song after a failed (not "not found") try. */
    public static final long RETRY_MS = 10 * 60_000;
    private static final int MAX_QUEUED = 24;

    private static ArtFetcher instance;

    private final Context app;
    private final ArtStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HashMap<String, ArrayList<Done>> jobs = new HashMap<>();   // main thread only
    private final HashMap<String, Long> retryAt = new HashMap<>();          // guarded by itself
    private final ThreadPoolExecutor pool;

    private ArtFetcher(Context c) {
        app = c.getApplicationContext();
        store = new ArtStore(app);
        LinkedBlockingDeque<Runnable> lifo = new LinkedBlockingDeque<Runnable>() {
            @Override public boolean offer(Runnable r) {
                offerFirst(r);
                while (size() > MAX_QUEUED) {
                    Runnable old = pollLast();
                    if (old instanceof Job) ((Job) old).drop();
                }
                return true;
            }
        };
        pool = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, lifo, r -> {
            Thread t = new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            }, "art-fetch");
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
    }

    public static synchronized ArtFetcher get(Context c) {
        if (instance == null) instance = new ArtFetcher(c);
        return instance;
    }

    /** True when the user allows covers from the internet (setting on by default). */
    public boolean enabled() { return Prefs.bool(app, Prefs.ART_ONLINE, true); }

    /** The downloaded cover for this song, or null. Any thread. */
    public File savedImage(Song s) {
        if (!enabled() || s.isExternal()) return null;
        return store.image(s.id, s.path);
    }

    /** Whether to look this song up now. Any thread except main (reads files). */
    public int plan(Song s) {
        if (!enabled() || s.isExternal() || s.title.trim().isEmpty()) return PLAN_NO;
        if (store.recentlyNotFound(s.id, s.path)) return PLAN_NO;
        synchronized (retryAt) {
            Long t = retryAt.get(key(s));
            if (t != null && System.currentTimeMillis() < t) return PLAN_LATER;
        }
        return onFreeNetwork() ? PLAN_TRY : PLAN_LATER;
    }

    /** Starts (or joins) the download for this song. Main thread. */
    public void fetch(Song s, Done d) {
        String k = key(s);
        ArrayList<Done> list = jobs.get(k);
        if (list != null) { list.add(d); return; }
        list = new ArrayList<>();
        list.add(d);
        jobs.put(k, list);
        pool.execute(new Job(s, k));
    }

    private void finish(String k, int outcome) {
        main.post(() -> {
            ArrayList<Done> list = jobs.remove(k);
            if (list != null) for (Done d : list) d.done(outcome);
        });
    }

    private final class Job implements Runnable {
        final Song s;
        final String k;

        Job(Song s, String k) { this.s = s; this.k = k; }

        void drop() { finish(k, DROPPED); }

        @Override public void run() {
            int outcome;
            try {
                outcome = lookUp(s);
            } catch (RuntimeException e) {
                Log.w(TAG, "lookup failed for " + s.id, e);
                outcome = LATER;
            }
            if (outcome == LATER) synchronized (retryAt) { retryAt.put(k, System.currentTimeMillis() + RETRY_MS); }
            finish(k, outcome);
        }
    }

    private int lookUp(Song s) {
        if (!enabled() || !onFreeNetwork()) return LATER;
        if (store.image(s.id, s.path) != null) return FOUND;
        String artist = s.artist.equals("Unknown artist") ? null : s.artist;
        String album = s.album.equals("Unknown album") ? null : s.album;
        String file = s.fileName();
        int dot = file.lastIndexOf('.');
        String raw = dot > 0 ? file.substring(0, dot) : file;
        OnlineArt.Result r = OnlineArt.find(s.title, artist, album, s.duration, raw);
        if (r.found()) {
            Log.i(TAG, "cover for \"" + s + "\" from " + r.source);
            return store.save(s.id, s.path, r.image) ? FOUND : LATER;
        }
        if (r.notFound) {
            Log.i(TAG, "no cover for \"" + s + "\"");
            store.markNotFound(s.id, s.path);
            return NOT_FOUND;
        }
        Log.i(TAG, "cover lookup for \"" + s + "\" failed, will retry later");
        return LATER;
    }

    /** Covers download only on Wi-Fi or another network that does not count data, never on mobile data. */
    private boolean onFreeNetwork() {
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String key(Song s) { return s.id + "|" + s.path; }
}
