package dev.player.lyrics;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Disk cache of online lookups, one small file per song. Remembers found lyrics,
 * "instrumental", and "not found" (the last one only for 7 days).
 */
final class LyricsCache {
    static final int FOUND = 0, NONE = 1, INSTRUMENTAL = 2;
    private static final long NONE_TTL_MS = 7L * 24 * 3600 * 1000;
    private static final int MAX_FILES = 2000;

    static final class Entry {
        final int kind;
        final long time;
        final String text;
        Entry(int kind, long time, String text) { this.kind = kind; this.time = time; this.text = text; }
    }

    private final File dir;

    LyricsCache(File filesDir) {
        dir = new File(filesDir, "lyrics");
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT); }

    /** Stable key for a song's online lookup. */
    static String key(String artist, String title, String album, int durationS) {
        String raw = norm(artist) + "\n" + norm(title) + "\n" + norm(album) + "\n" + durationS;
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", h[i]));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    /** Only this plain text file can accompany a shared song. Lookup status stays private. */
    File lyricsFile(String key) { return new File(dir, key + ".lrc"); }

    /** The entry, or null if missing or an expired "not found". */
    synchronized Entry get(String key) {
        File f = new File(dir, key);
        try {
            File lyrics = lyricsFile(key);
            if (lyrics.isFile()) {
                String text = new String(Files.readAllBytes(lyrics.toPath()), StandardCharsets.UTF_8);
                // A later failed search must not hide saved timing. Plain text can still need a search.
                if (!f.isFile() || LrcParser.parseTimed(text) != null)
                    return new Entry(FOUND, lyrics.lastModified(), text);
            }
            if (!f.isFile()) return null;
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            int a = s.indexOf('\n');
            int b = a < 0 ? -1 : s.indexOf('\n', a + 1);
            if (b < 0) return null;
            String kind = s.substring(0, a);
            long time = Long.parseLong(s.substring(a + 1, b));
            String text = s.substring(b + 1);
            switch (kind) {
                case "found":
                    put(key, FOUND, text); // Convert earlier downloads on first use.
                    return new Entry(FOUND, time, text);
                case "instrumental": return new Entry(INSTRUMENTAL, time, "");
                case "none":
                    if (System.currentTimeMillis() - time > NONE_TTL_MS) { f.delete(); return null; }
                    return new Entry(NONE, time, "");
                default: return null;
            }
        } catch (IOException | RuntimeException e) {
            f.delete();
            return null;
        }
    }

    synchronized void put(String key, int kind, String text) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        String content = kind == FOUND ? text :
                (kind == INSTRUMENTAL ? "instrumental" : "none") + "\n" + System.currentTimeMillis() + "\n";
        if (content == null) return;
        File tmp = new File(dir, key + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        File status = new File(dir, key), lyrics = lyricsFile(key);
        if (!tmp.renameTo(kind == FOUND ? lyrics : status)) { tmp.delete(); return; }
        // An unsuccessful timing lookup must preserve the original text for sharing.
        if (kind == FOUND) status.delete();
        else trim();
    }

    synchronized void remove(String key) { new File(dir, key).delete(); lyricsFile(key).delete(); }

    /** Only discard lookup results without lyrics. Keep old downloads until converted too. */
    private void trim() {
        File[] files = dir.listFiles((folder, name) -> !name.endsWith(".lrc"));
        if (files == null || files.length <= MAX_FILES) return;
        java.util.Arrays.sort(files, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
        int excess = files.length - MAX_FILES;
        for (File file : files) {
            if (excess <= 0) break;
            // Old downloads start with "found", status files with "none" or "instrumental".
            try (var in = new java.io.FileInputStream(file)) {
                int first = in.read();
                if ((first == 'n' || first == 'i') && file.delete()) excess--;
            } catch (IOException ignored) {}
        }
    }
}
