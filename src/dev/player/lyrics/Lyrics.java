package dev.player.lyrics;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import dev.player.Prefs;
import dev.player.library.Song;
import dev.player.tags.TagReader;
import dev.player.tags.Tags;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Finds timed lyrics for a song. Sources, in order: embedded tags, a .lrc file with the same name
 * next to the song, then LRCLIB online (only when Prefs.LYRICS_ONLINE is on, default true).
 * Online answers are cached on disk;
 * "not found" is kept for 7 days. All callbacks arrive on the main thread.
 */
public final class Lyrics {
    private Lyrics() {}

    public static final int FOUND = 0, NOT_FOUND = 1, ERROR = 2, INSTRUMENTAL = 3;
    public static final int SRC_NONE = 0, SRC_TAGS = 1, SRC_FILE = 2, SRC_ONLINE = 3;

    /** Outcome of a lookup. */
    public static final class Result {
        public final int status, source;
        /** The lyrics when status is FOUND, else null. */
        public final LyricsDoc doc;
        /** True if online was asked (now or from the cache). */
        public final boolean onlineTried;

        Result(int status, int source, LyricsDoc doc, boolean onlineTried) {
            this.status = status;
            this.source = source;
            this.doc = doc;
            this.onlineTried = onlineTried;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService LOCAL = Executors.newSingleThreadExecutor(r -> daemon(r, "lyrics-local"));
    /** One request at a time, to be polite to the free service. */
    private static final ExecutorService NET = Executors.newSingleThreadExecutor(r -> daemon(r, "lyrics-net"));
    private static LyricsCache cache;
    /** Song path -> has lyrics (true/false), from earlier lookups. */
    private static final Map<String, Boolean> HAS = new LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 1000; }
    };
    /** Song path -> callbacks waiting on a has() check. */
    private static final HashMap<String, java.util.ArrayList<Consumer<Boolean>>> HAS_WAITING = new HashMap<>();

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    }

    private static synchronized LyricsCache cache(Context c) {
        if (cache == null) cache = new LyricsCache(c);
        return cache;
    }

    // ---------------------------------------------------------------- public API

    /**
     * Loads lyrics for s. forceOnline asks LRCLIB even if the setting is off or a
     * "not found" is cached (the "Search online" button). Calls back once, on the main thread.
     */
    public static void load(Context c, Song s, boolean forceOnline, Consumer<Result> cb) {
        Context app = c.getApplicationContext();
        if (s == null) { MAIN.post(() -> cb.accept(new Result(NOT_FOUND, SRC_NONE, null, false))); return; }
        boolean online = forceOnline || Prefs.bool(app, Prefs.LYRICS_ONLINE, true);
        LOCAL.execute(() -> {
            Result local = forceOnline ? null : local(s);
            if (local != null) { deliver(s, local, cb); return; }
            if (!forceOnline) {
                LyricsDoc received = LrcParser.parseTimed(receivedText(app, s));
                if (received != null) { deliver(s, new Result(FOUND, SRC_FILE, received, false), cb); return; }
            }
            OnlineKey k = new OnlineKey(s);
            if (!forceOnline) {
                Result cached = fromCache(app, k);
                if (cached != null) { deliver(s, cached, cb); return; }
                if (!online) { deliver(s, new Result(NOT_FOUND, SRC_NONE, null, false), cb); return; }
            }
            NET.execute(() -> deliver(s, fetch(app, k, forceOnline), cb));
        });
    }

    /**
     * Whether s has lyrics, as fast as possible: answers right away from memory when known,
     * otherwise checks tags, the .lrc file, the disk cache and (if allowed) LRCLIB in the background.
     * Network trouble answers false (and is not remembered). Callback on the main thread.
     */
    public static void has(Context c, Song s, Consumer<Boolean> cb) {
        if (s == null) { cb.accept(false); return; }
        Boolean known = hasCached(s);
        if (known != null) { cb.accept(known); return; }
        synchronized (HAS_WAITING) {
            java.util.ArrayList<Consumer<Boolean>> list = HAS_WAITING.get(s.path);
            if (list != null) { list.add(cb); return; }
            list = new java.util.ArrayList<>();
            list.add(cb);
            HAS_WAITING.put(s.path, list);
        }
        load(c, s, false, r -> {
            boolean yes = r.status == FOUND;
            java.util.ArrayList<Consumer<Boolean>> list;
            synchronized (HAS_WAITING) { list = HAS_WAITING.remove(s.path); }
            if (list != null) for (Consumer<Boolean> x : list) x.accept(yes);
        });
    }

    /** The remembered answer for s, or null if not looked up yet. Fast, main thread. */
    public static Boolean hasCached(Song s) {
        if (s == null) return false;
        synchronized (HAS) { return HAS.get(s.path); }
    }

    // ---------------------------------------------------------------- steps

    private static void deliver(Song s, Result r, Consumer<Result> cb) {
        if (r.status != ERROR) synchronized (HAS) { HAS.put(s.path, r.status == FOUND); }
        MAIN.post(() -> cb.accept(r));
    }

    /** No network request or parsing on the playback path. */
    public static File forSharing(Context c, Song song) {
        File local = sidecar(song.path);
        if (local != null) return local;
        File file = cache(c).lyricsFile(new OnlineKey(song).key);
        return file.isFile() && file.length() > 0 && file.length() < (1 << 20) ? file : null;
    }

    private static String receivedKey(Context c, Song song) {
        return "shared-" + java.util.UUID.nameUUIDFromBytes(song.sharedKey(c).getBytes(StandardCharsets.UTF_8));
    }

    private static String receivedText(Context c, Song song) {
        LyricsCache.Entry entry = cache(c).get(receivedKey(c, song));
        return entry == null ? null : entry.text;
    }

    /** Read the same timed text as the player without making an online request. Worker only. */
    public static String sharedText(Context c, Song song) {
        Tags tags = TagReader.read(song.path);
        if (LrcParser.parseTimed(tags.syncedLyrics) != null) return tags.syncedLyrics;
        if (LrcParser.parseTimed(tags.lyrics) != null) return tags.lyrics;
        String sidecar = readLrc(song.path);
        if (LrcParser.parseTimed(sidecar) != null) return sidecar;
        String received = receivedText(c, song);
        if (LrcParser.parseTimed(received) != null) return received;
        var entry = cache(c).get(new OnlineKey(song).key);
        if (entry != null && entry.kind == LyricsCache.FOUND && LrcParser.parseTimed(entry.text) != null)
            return entry.text;
        if (received != null) return received;
        return sidecar != null ? sidecar : tags.lyrics;
    }

    public static boolean acceptShared(Context c, Song song, String text) {
        LyricsDoc doc = LrcParser.parse(text);
        if (doc == null) return false;
        cache(c).put(receivedKey(c, song), LyricsCache.FOUND, text);
        if (doc.synced) synchronized (HAS) { HAS.put(song.path, true); }
        return true;
    }

    /** Keep received lyrics available even if Android blocks a separate file in Music. */
    public static void keepReceived(Context c, Song song) {
        String text = readLrc(song.path);
        if (text == null || LrcParser.parse(text) == null) return;
        cache(c).put(new OnlineKey(song).key, LyricsCache.FOUND, text);
    }

    /** Embedded tags and the .lrc file. Null if neither has lyrics. */
    static Result local(Song s) {
        Tags t = TagReader.read(s.path);
        LyricsDoc sylt = LrcParser.parseTimed(t.syncedLyrics);
        if (sylt != null && sylt.synced) return new Result(FOUND, SRC_TAGS, sylt, false);
        LyricsDoc tag = LrcParser.parseTimed(t.lyrics);
        if (tag != null && tag.synced) return new Result(FOUND, SRC_TAGS, tag, false);
        // Huddle puts received lyrics next to the audio even before it enters the library.
        LyricsDoc file = LrcParser.parseTimed(readLrc(s.path));
        if (file != null && file.synced) return new Result(FOUND, SRC_FILE, file, false);
        return null;
    }

    /** Text of "song.lrc" next to "song.ext", or null. */
    static String readLrc(String path) {
        File f = sidecar(path);
        if (f == null) return null;
        try {
            return decode(readAll(f));
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static File sidecar(String path) {
        if (path == null) return null;
        int dot = path.lastIndexOf('.'), slash = path.lastIndexOf('/');
        String base = dot > slash ? path.substring(0, dot) : path;
        for (String ext : new String[] {".lrc", ".LRC", ".Lrc"}) {
            File f = new File(base + ext);
            if (f.isFile() && f.length() > 0 && f.length() < (1 << 20)) return f;
        }
        return null;
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    /** UTF-8 (with or without BOM), UTF-16 with BOM, else Windows-1252. */
    static String decode(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            try { return new String(b, "windows-1252"); } catch (java.io.UnsupportedEncodingException x) { return new String(b, StandardCharsets.ISO_8859_1); }
        }
    }

    /** What we send online for a song. */
    static final class OnlineKey {
        final String artist, title, album, key;
        final int durationS;

        OnlineKey(Song s) {
            artist = "Unknown artist".equals(s.artist) ? null : s.artist;
            album = "Unknown album".equals(s.album) ? null : s.album;
            title = s.title;
            durationS = Math.max(0, Math.round(s.duration / 1000f));
            key = LyricsCache.key(artist, title, album, durationS);
        }
    }

    private static Result fromCache(Context app, OnlineKey k) {
        LyricsCache.Entry e = cache(app).get(k.key);
        if (e == null) return null;
        switch (e.kind) {
            case LyricsCache.FOUND: {
                LyricsDoc d = LrcParser.parseTimed(e.text);
                return d == null ? null : new Result(FOUND, SRC_ONLINE, d, true);
            }
            case LyricsCache.INSTRUMENTAL: return new Result(INSTRUMENTAL, SRC_ONLINE, null, true);
            default: return new Result(NOT_FOUND, SRC_ONLINE, null, true);
        }
    }

    private static Result fetch(Context app, OnlineKey k, boolean force) {
        if (!force) {
            // Another request may have filled the cache while this one waited.
            Result again = fromCache(app, k);
            if (again != null) return again;
        }
        try {
            LrcLib.Hit h = LrcLib.find(k.artist, k.title, k.album, k.durationS);
            LyricsDoc d = h == null ? null : LrcParser.parseTimed(h.synced);
            if (d == null) {
                boolean instrumental = h != null && h.instrumental;
                cache(app).put(k.key, instrumental ? LyricsCache.INSTRUMENTAL : LyricsCache.NONE, null);
                return new Result(instrumental ? INSTRUMENTAL : NOT_FOUND, SRC_ONLINE, null, true);
            }
            cache(app).put(k.key, LyricsCache.FOUND, h.synced);
            return new Result(FOUND, SRC_ONLINE, d, true);
        } catch (IOException | RuntimeException e) {
            return new Result(ERROR, SRC_ONLINE, null, true);
        }
    }
}
