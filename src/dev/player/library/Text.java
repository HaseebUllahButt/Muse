package dev.player.library;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Text helpers shared by sorting, the letter bar and search: accent folding and the letter section of a name. */
public final class Text {
    private Text() {}

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    /** Lower-case with accents removed ("Éte" -> "ete"). Never null. */
    public static String fold(String s) {
        if (s == null || s.isEmpty()) return "";
        boolean ascii = true;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) { ascii = false; break; }
        if (ascii) return s.toLowerCase(Locale.ROOT);
        String n = Normalizer.normalize(s, Normalizer.Form.NFD);
        return MARKS.matcher(n).replaceAll("").toLowerCase(Locale.ROOT);
    }

    /** Letter-bar group of a folded key: 0 = starts with a digit, 1 = a Latin letter, 2 = anything else. */
    public static int rank(String folded) {
        if (folded == null || folded.isEmpty()) return 2;
        char c = folded.charAt(0);
        if (c >= '0' && c <= '9') return 0;
        if (c >= 'a' && c <= 'z') return 1;
        return 2;
    }

    /** Compares two folded keys in letter-bar order: digits, then A-Z, then everything else. */
    public static int compareKeys(String a, String b) {
        int c = Integer.compare(rank(a), rank(b));
        return c != 0 ? c : a.compareTo(b);
    }
}
