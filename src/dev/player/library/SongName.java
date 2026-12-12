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
        base = base.replace('|', '｜');
        int i = base.indexOf('｜');
        if (i <= 0 || i != base.lastIndexOf('｜')) return null;
        String t = translate(base.substring(0, i).trim(), SAFE, UNSAFE);
        String a = translate(base.substring(i + 1).trim(), SAFE, UNSAFE);
        return t.isEmpty() || a.isEmpty() ? null : new String[]{t, a};
    }

    /** Use the same fields for new scans, search, Huddle matching and display. Never move the source file. */
    static String[] fields(String base, String title, String artist) {
        String[] named = parse(base);
        if (named != null) return named;
        String a = artist == null ? "" : artist.trim();
        if (a.equalsIgnoreCase("<unknown>") || a.equalsIgnoreCase("Unknown artist")) a = "";
        String t = title == null ? "" : title.trim();
        boolean fromFile = t.isEmpty() || t.equals(base);
        if (fromFile) t = base;
        if (fromFile || (t.contains("_") && !t.contains(" "))) {
            t = t.replaceAll("_{2,}", " - ").replace('_', ' ')
                    .replaceAll("(?i)[(\\[]\\s*\\d{2,4}\\s*k(bps)?\\s*[)\\]]", "")
                    .replaceFirst("^\\d{1,3}\\s*[-.]\\s+", "")
                    .replaceAll("\\s+", " ").trim();
        }
        named = parse(t);
        if (named != null && (a.isEmpty() || a.equalsIgnoreCase(named[1]))) return named;
        for (String sep : new String[]{" - ", " – ", " — "}) {
            int dash = t.indexOf(sep);
            if (dash <= 0 || dash + sep.length() >= t.length()) continue;
            String left = t.substring(0, dash).trim(), right = t.substring(dash + sep.length()).trim();
            if (a.isEmpty() && fromFile) {
                boolean titleFirst = base.contains("___");
                a = titleFirst ? right : left;
                t = titleFirst ? left : right;
            } else if (a.equalsIgnoreCase(left)) t = right;
            else if (a.equalsIgnoreCase(right)) t = left;
            break;
        }
        return new String[]{t.isEmpty() ? "Untitled" : t, a.isEmpty() ? "Unknown artist" : a};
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
