package dev.player.library;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Android shared storage rejects the ASCII pipe. Use its full-width form only on disk. */
public final class SongName {
    private static final String SEP = " ｜ ";
    private static final String UNSAFE = "\\/:*?\"<>";
    private static final String SAFE = "＼／：＊？＂＜＞";
    private static final Pattern SUFFIX = Pattern.compile(
            "(?i)\\s*(?:[|｜]|[-–—] |[(\\[])\\s*(?:official (?:music )?(?:audio|video|lyrics?|lyrics? video|visuali[sz]er)"
            + "|lyrics? video|\\d{2,4}\\s*k(?:bps)?|HD|4K)\\s*[)\\]]?\\s*$");

    private static final Pattern UNDERSCORES = Pattern.compile("_{2,}"), SPACES = Pattern.compile("\\s+"),
            RATE = Pattern.compile("(?i)[(\\[]\\s*\\d{2,4}\\s*k(bps)?\\s*[)\\]]"),
            NUMBER = Pattern.compile("^\\d{1,3}\\s*[-.]\\s+"),
            CONTROL = Pattern.compile("[|｜\\p{Cntrl}]+"), DOTS = Pattern.compile("^[. ]+");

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

    /** A quick look at the end of the name. Most names have no suffix, and the full check is slow on a big library. */
    private static boolean maySuffix(String s) {
        int end = s.length();
        boolean bracket = false;
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == ' ' || c >= '\t' && c <= '\r') end--;
            else if (!bracket && (c == ')' || c == ']')) { bracket = true; end--; }
            else return c > 127 || "ocsrkdOCSRKD".indexOf(c) >= 0;
        }
        return false;
    }

    private static String clean(String value) {
        if (!maySuffix(value)) return value.trim();
        String old;
        do {
            old = value;
            value = SUFFIX.matcher(old).replaceFirst("").trim();
        } while (!old.equals(value));
        return value;
    }

    private static String[] inOrder(String[] pair, String artist) {
        if (!artist.isEmpty() && artist.equalsIgnoreCase(pair[0])) return new String[]{pair[1], artist};
        return pair;
    }

    /** Use the same fields for new scans, search, Huddle matching and display. */
    static String[] fields(String base, String title, String artist) {
        String a = artist == null ? "" : artist.trim();
        if (a.equalsIgnoreCase("<unknown>") || a.equalsIgnoreCase("Unknown artist")) a = "";
        String[] named = parse(base);
        if (named != null && base.contains(SEP) && !(maySuffix(base) && SUFFIX.matcher(base).find())
                && (title == null || !title.trim().equalsIgnoreCase(named[1]))) return named;
        named = parse(clean(base));
        if (named != null) return inOrder(named, a);
        String t = title == null ? "" : title.trim();
        boolean fromFile = t.isEmpty() || t.equals(base);
        if (fromFile) t = base;
        if (fromFile || (t.contains("_") && !t.contains(" "))) {
            if (t.contains("__")) t = UNDERSCORES.matcher(t).replaceAll(" - ");
            t = t.replace('_', ' ');
            if (t.indexOf('(') >= 0 || t.indexOf('[') >= 0) t = RATE.matcher(t).replaceAll("");
            if (!t.isEmpty() && t.charAt(0) >= '0' && t.charAt(0) <= '9') t = NUMBER.matcher(t).replaceFirst("");
            t = SPACES.matcher(t).replaceAll(" ").trim();
        }
        t = clean(t);
        named = parse(t);
        if (named != null && (a.isEmpty() || a.equalsIgnoreCase(named[1]) || a.equalsIgnoreCase(named[0])))
            return inOrder(named, a);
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

    /**
     * True when the title and artist come from real tags. Android copies the file name into the title when a
     * file has no tags; renaming from a guess like that could turn a good name into a wrong one.
     */
    static boolean fromTags(String base, String title, String artist) {
        String t = title == null ? "" : title.trim(), a = artist == null ? "" : artist.trim();
        return !t.isEmpty() && !t.equals(base) && !a.isEmpty()
                && !a.equalsIgnoreCase("<unknown>") && !a.equalsIgnoreCase("Unknown artist");
    }

    /** Null when there is no safe change. Preserve extensions, existing names and ambiguous titles. */
    static String newFileName(String file, String title, String artist) {
        int dot = file.lastIndexOf('.');
        if (dot < 1 || dot == file.length() - 1 || title.equals("Untitled") || artist.equals("Unknown artist")
                || title.contains("|") || title.contains("｜") || artist.contains("|") || artist.contains("｜")) return null;
        String name = fileName(title, artist) + file.substring(dot);
        return file.equals(name) ? null : name;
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
        String s = CONTROL.matcher(text).replaceAll(" ");
        s = DOTS.matcher(SPACES.matcher(s).replaceAll(" ")).replaceFirst("").trim();
        return s.isEmpty() ? fallback : translate(s, UNSAFE, SAFE);
    }

    private static String translate(String text, String from, String to) {
        for (int i = 0; i < from.length(); i++) text = text.replace(from.charAt(i), to.charAt(i));
        return text;
    }
}
