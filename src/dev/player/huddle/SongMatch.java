package dev.player.huddle;

import dev.player.library.Text;
import java.util.regex.Pattern;

final class SongMatch {
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");

    static String key(String title, String artist) {
        String a = clean(artist), t = clean(title);
        if (a.isEmpty() || t.isEmpty() || a.equals("unknown artist") || a.equals("unknown")) return null;
        return a + "\n" + t;
    }

    private static String clean(String value) {
        return SEPARATORS.matcher(Text.fold(value)).replaceAll(" ").trim();
    }

    // Allow a little encoder padding, but keep edits and extended versions separate.
    static boolean sameLength(int a, int b) {
        return a > 0 && b > 0 && Math.abs((long) a - b) <= 300;
    }
}
