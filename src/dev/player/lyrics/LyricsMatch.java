package dev.player.lyrics;

import java.util.Locale;

/** Check the recording before saving its timing. Keep version names such as "Live" and "Remix". */
final class LyricsMatch {
    private final String artist, primary, title, album;
    private final int seconds;

    LyricsMatch(String artist, String title, String album, int seconds) {
        this.artist = fold(artist);
        this.primary = artist == null ? "" : fold(mainArtist(artist));
        this.title = fold(cleanTitle(title));
        this.album = fold(album);
        this.seconds = seconds;
    }

    /** A negative score rejects the result. Prefer the closest duration over search order. */
    int score(String by, String track, String release, double duration) {
        if (track == null || title.isEmpty() || !title.equals(fold(cleanTitle(track)))) return -1;
        boolean sameArtist = artist.equals(fold(by));
        if (!artist.isEmpty() && !sameArtist
                && (by == null || primary.isEmpty() || !primary.equals(fold(mainArtist(by))))) return -1;
        double diff = seconds > 0 ? Math.abs(duration - seconds) : 0;
        if (seconds > 0 && (!(duration > 0) || diff > 2)) return -1;
        int score = 3000 - (int) Math.round(diff * 1000);
        if (sameArtist) score += 500;
        if (!album.isEmpty() && album.equals(fold(release))) score += 250;
        return score;
    }

    private static String fold(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[’']", "")
                .replaceAll("[^\\p{L}\\p{N}\\p{M}]+", " ").trim();
    }

    /** Drops video/quality noise: "(Official Video)", "[HD]", "(256k)", "｜ Channel", underscores... */
    static String cleanTitle(String t) {
        String s = t.replace('_', ' ');
        s = s.replaceAll("(?i)\\.(mp3|m4a|flac|opus|ogg|wav)$", "");
        String version = "\\b(?:live|remix|acoustic|radio edit|instrumental)\\b";
        s = s.replaceAll("(?i)[｜|](?!.*" + version + ").*$", "");
        s = s.replaceAll("(?i)[(\\[](?![^)\\]]*" + version + ")[^)\\]]*"
                + "(official|video|audio|lyric|visuali[sz]er|\\bhd\\b|\\b4k\\b|full version|remaster)[^)\\]]*[)\\]]", " ");
        s = s.replaceAll("(?i)\\(\\d+k\\)", " ");
        s = s.replaceAll("(?i)\\s(feat\\.?|ft\\.?)\\s.*$", "");
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? t.trim() : s;
    }

    /** First artist of "A, B & C" / "A feat. B" / "A; B". */
    static String mainArtist(String a) {
        String s = a.split("(?i)\\s*(,|;|&|/|\\sx\\s|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sand\\s)\\s*", 2)[0].trim();
        return s.isEmpty() ? a.trim() : s;
    }
}
