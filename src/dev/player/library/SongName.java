package dev.player.library;

import java.nio.charset.StandardCharsets;

/** Android shared storage rejects the ASCII pipe. Use its full-width form only on disk. */
public final class SongName {
    private static final String SEP = " ｜ ";
    private static final String UNSAFE = "\\/:*?\"<>";
    private static final String SAFE = "＼／：＊？＂＜＞";

    private SongName() {}

    public static String label(String title, String artist) {
        return title + " | " + artist.replace("; ", ", ");
    }

    /** Read the two fields separately so search, lyrics and Huddle matching still use the song title. */
    static String[] parse(String base) {
        int i = base.indexOf(SEP);
        if (i <= 0 || i != base.lastIndexOf(SEP)) return null;
        String t = translate(base.substring(0, i).trim(), SAFE, UNSAFE);
        String a = translate(base.substring(i + SEP.length()).trim(), SAFE, UNSAFE);
        return t.isEmpty() || a.isEmpty() ? null : new String[]{t, a};
    }

    public static String fileName(String title, String artist) {
        String t = part(title, "Untitled"), a = part(artist, "Unknown artist").replace("; ", ", ");
        // Keep both fields and leave space for the suffix and Android's collision number.
        while ((t + SEP + a).getBytes(StandardCharsets.UTF_8).length > 236) {
            if (t.length() > a.length()) t = t.substring(0, t.offsetByCodePoints(t.length(), -1));
            else a = a.substring(0, a.offsetByCodePoints(a.length(), -1));
        }
        return t.trim() + SEP + a.trim();
    }

    private static String part(String text, String fallback) {
        if (text == null) return fallback;
        String s = text.replaceAll("[|｜\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").replaceFirst("^[. ]+", "").trim();
        return s.isEmpty() ? fallback : translate(s, UNSAFE, SAFE);
    }

    private static String translate(String text, String from, String to) {
        for (int i = 0; i < from.length(); i++) text = text.replace(from.charAt(i), to.charAt(i));
        return text;
    }
}
