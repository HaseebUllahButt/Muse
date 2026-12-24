package dev.player.huddle;

import java.util.regex.Pattern;

final class SongMatch {
    private static final Pattern TRACK_ID = Pattern.compile("[0-9a-z]{1,13}-[0-9a-z]{1,6}-[0-9a-f]{1,8}");

    /** Save only IDs in the format that TrackInfo.keyFor generates. */
    static boolean validId(String key) { return key != null && TRACK_ID.matcher(key).matches(); }

    /** A replaced file must not inherit the old recording's ID. */
    static String localId(long mediaId, long size) { return mediaId + ":" + size; }
}
