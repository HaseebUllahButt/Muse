package dev.player.tags;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;

import dev.player.library.Song;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Reads embedded lyrics, ReplayGain and stream format from audio files, with no outside libraries.
 * Header parsing first (TagParser); Android's MediaExtractor fills any gaps.
 * Results are cached in memory per path + size + last-modified, so a changed file is read again.
 */
public final class TagReader {
    private TagReader() {}

    private static final int CACHE_SIZE = 300;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tag-reader");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private static final class Entry {
        final long size, modified;
        final Tags tags;
        Entry(long size, long modified, Tags tags) { this.size = size; this.modified = modified; this.tags = tags; }
    }

    private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<String, Entry>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Entry> e) { return size() > CACHE_SIZE; }
    };

    /**
     * Tags for the file at path. Blocking (disk reads): call off the main thread.
     * Never null and never throws; an unreadable file gives empty Tags.
     */
    public static Tags read(String path) {
        if (path == null || path.isEmpty()) return new Tags();
        File f = new File(path);
        long size = f.length(), mod = f.lastModified();
        synchronized (CACHE) {
            Entry e = CACHE.get(path);
            if (e != null && e.size == size && e.modified == mod) return e.tags;
        }
        Tags t = TagParser.parse(f);
        if (!t.hasFormat() || t.durationMs <= 0) fillFromExtractor(path, size, t);
        synchronized (CACHE) { CACHE.put(path, new Entry(size, mod, t)); }
        return t;
    }

    /** Cached tags if this exact file version was read before, else null. Fast, any thread. */
    public static Tags cached(String path) {
        if (path == null) return null;
        File f = new File(path);
        synchronized (CACHE) {
            Entry e = CACHE.get(path);
            if (e != null && e.size == f.length() && e.modified == f.lastModified()) return e.tags;
        }
        return null;
    }

    /**
     * Ready-made meta line, e.g. "FLAC  44.1 kHz  16 bit" or "MP3  320 kbps"; null if unknown.
     * Blocking on first use for a file: call off the main thread, or use the async version.
     */
    public static String formatLine(Song s) {
        return s == null ? null : read(s.path).formatLine();
    }

    /** Async formatLine: calls back on the main thread (right away if cached). */
    public static void formatLine(Song s, Consumer<String> cb) {
        if (s == null) { cb.accept(null); return; }
        Tags hit = cached(s.path);
        if (hit != null) { cb.accept(hit.formatLine()); return; }
        WORKER.execute(() -> {
            String line = formatLine(s);
            MAIN.post(() -> cb.accept(line));
        });
    }

    /** Async read: calls back on the main thread. */
    public static void read(Song s, Consumer<Tags> cb) {
        WORKER.execute(() -> {
            Tags t = read(s == null ? null : s.path);
            MAIN.post(() -> cb.accept(t));
        });
    }

    /** Forgets all cached results (for example after a rescan). */
    public static void clearCache() {
        synchronized (CACHE) { CACHE.clear(); }
    }

    // ---------------------------------------------------------------- MediaExtractor fallback

    private static void fillFromExtractor(String path, long fileSize, Tags t) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(path);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                if (t.codec == null) {
                    t.codec = codecName(mime, path);
                    t.lossless = isLossless(mime);
                }
                if (t.sampleRate <= 0 && mf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) t.sampleRate = mf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                if (t.channels <= 0 && mf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) t.channels = mf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (t.durationMs <= 0 && mf.containsKey(MediaFormat.KEY_DURATION)) t.durationMs = mf.getLong(MediaFormat.KEY_DURATION) / 1000;
                if (t.bitsPerSample <= 0) {
                    if (mf.containsKey("bits-per-sample")) t.bitsPerSample = mf.getInteger("bits-per-sample");
                    else if (mf.containsKey(MediaFormat.KEY_PCM_ENCODING)) t.bitsPerSample = pcmBits(mf.getInteger(MediaFormat.KEY_PCM_ENCODING));
                }
                if (t.bitrate <= 0) {
                    if (mf.containsKey(MediaFormat.KEY_BIT_RATE)) t.bitrate = Math.round(mf.getInteger(MediaFormat.KEY_BIT_RATE) / 1000f);
                    else if (t.durationMs > 0) t.bitrate = (int) Math.round(fileSize * 8.0 / t.durationMs);
                }
                break;
            }
        } catch (Exception | LinkageError ignored) {
            // Unsupported file: leave as is.
        } finally {
            ex.release();
        }
    }

    private static String codecName(String mime, String path) {
        switch (mime) {
            case MediaFormat.MIMETYPE_AUDIO_MPEG: return "MP3";
            case MediaFormat.MIMETYPE_AUDIO_AAC: return "AAC";
            case MediaFormat.MIMETYPE_AUDIO_FLAC: return "FLAC";
            case MediaFormat.MIMETYPE_AUDIO_OPUS: return "OPUS";
            case MediaFormat.MIMETYPE_AUDIO_VORBIS: return "VORBIS";
            case MediaFormat.MIMETYPE_AUDIO_RAW: return "WAV";
            case MediaFormat.MIMETYPE_AUDIO_AC3: return "AC3";
            case MediaFormat.MIMETYPE_AUDIO_EAC3: return "EAC3";
            case MediaFormat.MIMETYPE_AUDIO_AMR_NB: case MediaFormat.MIMETYPE_AUDIO_AMR_WB: return "AMR";
            case "audio/alac": return "ALAC";
            default: {
                int dot = path.lastIndexOf('.');
                return dot >= 0 ? path.substring(dot + 1).toUpperCase(Locale.ROOT) : mime.substring(6).toUpperCase(Locale.ROOT);
            }
        }
    }

    private static boolean isLossless(String mime) {
        return mime.equals(MediaFormat.MIMETYPE_AUDIO_FLAC) || mime.equals(MediaFormat.MIMETYPE_AUDIO_RAW) || mime.equals("audio/alac");
    }

    private static int pcmBits(int enc) {
        switch (enc) {
            case 3: return 8;    // ENCODING_PCM_8BIT
            case 2: return 16;   // ENCODING_PCM_16BIT
            case 21: return 24;  // ENCODING_PCM_24BIT_PACKED
            case 22: return 32;  // ENCODING_PCM_32BIT
            case 4: return 32;   // ENCODING_PCM_FLOAT
            default: return 0;
        }
    }
}
