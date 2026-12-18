package dev.player.lyrics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** A matching file next to the audio. The private copy also works in read-only folders. */
final class LyricsFile {
    private static final String[] EXTENSIONS = {".lrc", ".LRC", ".Lrc"};
    private static final int LIMIT = 1 << 20;

    private static String base(String path) {
        int dot = path.lastIndexOf('.');
        return dot > path.lastIndexOf('/') ? path.substring(0, dot) : path;
    }

    static File find(String path) {
        if (path == null || path.isEmpty()) return null;
        String base = base(path);
        for (String ext : EXTENSIONS) {
            File f = new File(base + ext);
            if (f.isFile() && f.length() > 0 && f.length() < LIMIT) return f;
        }
        return null;
    }

    /** Never replace a listener's own file, even if it is empty or has no timing. */
    static synchronized void save(String path, String text) {
        File audio = new File(path);
        if (!audio.isAbsolute() || !audio.isFile()) return;
        String base = base(path);
        try {
            for (String ext : EXTENSIONS) if (new File(base + ext).exists()) return;
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length >= LIMIT) return;
            File part = File.createTempFile(".lyrics-", ".tmp", audio.getParentFile());
            try {
                Files.write(part.toPath(), bytes);
                Files.move(part.toPath(), new File(base + ".lrc").toPath());
            } finally {
                part.delete();
            }
        } catch (IOException | SecurityException ignored) {
            // Android can allow reading music but block writing next to it.
        }
    }
}
