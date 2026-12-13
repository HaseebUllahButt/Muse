package dev.player.huddle;

import dev.player.library.Text;
import java.util.regex.Pattern;

final class SongMatch {
    private static final Pattern TRACK_ID = Pattern.compile("[0-9a-z]{1,13}-[0-9a-z]{1,6}-[0-9a-f]{1,8}");

    /** Save only IDs in the format that TrackInfo.keyFor generates. */
    static boolean validId(String key) { return key != null && TRACK_ID.matcher(key).matches(); }

    /** A replaced file must not inherit the old recording's ID. */
    static String localId(long mediaId, long size) { return mediaId + ":" + size; }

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
