package dev.player.playlists;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import dev.player.library.Library;
import dev.player.library.Song;

/** Reads and writes M3U / M3U8 playlist text. */
public final class M3u {
    private M3u() {}

    /** Result of parsing: matched songs and how many entries had no match in the library. */
    public static final class Parsed {
        public final List<Song> songs = new ArrayList<>();
        public int missing;
    }

    /** Builds extended M3U text with full paths. */
    public static String write(List<Song> songs) {
        StringBuilder b = new StringBuilder("#EXTM3U\n");
        for (Song s : songs) {
            b.append("#EXTINF:").append(Math.max(-1, s.duration / 1000)).append(',')
                    .append(s.artist).append(" - ").append(s.title).append('\n')
                    .append(s.path).append('\n');
        }
        return b.toString();
    }

    /**
     * Matches each entry to a library song: exact path first, then the longest matching path ending, then the
     * file name alone. Windows separators and "file://" prefixes are handled.
     */
    public static Parsed parse(String text, Library lib) {
        Parsed out = new Parsed();
        HashMap<String, Song> byPath = new HashMap<>();
        HashMap<String, List<Song>> byName = new HashMap<>();
        for (Song s : lib.songs()) {
            byPath.put(s.path.toLowerCase(Locale.ROOT), s);
            byName.computeIfAbsent(s.fileName().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(s);
        }
        if (text.startsWith("﻿")) text = text.substring(1);
        for (String raw : text.split("\r?\n|\r")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("file://")) line = android.net.Uri.decode(line.substring(7));
            line = line.replace('\\', '/');
            Song hit = byPath.get(line.toLowerCase(Locale.ROOT));
            if (hit == null) hit = bySuffix(line, byName);
            if (hit != null) out.songs.add(hit); else out.missing++;
        }
        return out;
    }

    private static Song bySuffix(String path, HashMap<String, List<Song>> byName) {
        String lower = path.toLowerCase(Locale.ROOT);
        String name = lower.substring(lower.lastIndexOf('/') + 1);
        List<Song> same = byName.get(name);
        if (same == null || same.isEmpty()) return null;
        if (same.size() == 1) return same.get(0);
        // several files share the name: pick the one whose path shares the longest ending
        String rel = lower;
        while (rel.startsWith("../") || rel.startsWith("./")) rel = rel.substring(rel.indexOf('/') + 1);
        Song best = same.get(0);
        int bestLen = -1;
        for (Song s : same) {
            String p = s.path.toLowerCase(Locale.ROOT);
            int n = commonSuffix(p, rel);
            if (n > bestLen) { bestLen = n; best = s; }
        }
        return best;
    }

    private static int commonSuffix(String a, String b) {
        int i = a.length() - 1, j = b.length() - 1, n = 0;
        while (i >= 0 && j >= 0 && a.charAt(i) == b.charAt(j)) { i--; j--; n++; }
        return n;
    }
}
