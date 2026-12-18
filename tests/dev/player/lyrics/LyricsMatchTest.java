package dev.player.lyrics;

public final class LyricsMatchTest {
    public static void main(String[] args) {
        var song = new LyricsMatch("Artist", "Sample (Official Video)", "Release", 180);
        int best = song.score("ARTIST", "Sample", "Release", 180);
        check(best >= 0, "match title without video label");
        check(best > song.score("Artist", "Sample", "Release", 181), "closest recording");
        check(best > song.score("Artist", "Sample", "Other", 180), "same album");
        check(song.score("Other", "Sample", "Release", 180) < 0, "wrong singer");
        check(song.score("Artist", "Sample (Live)", "Release", 180) < 0, "live version");
        check(song.score("Artist", "Sample (Live Video)", "Release", 180) < 0, "live video");
        check(song.score("Artist", "Sample | Live", "Release", 180) < 0, "live suffix");
        check(song.score("Artist", "Sample - Remix", "Release", 180) < 0, "remix");
        check(song.score("Artist", "Sample", "Release", 183) < 0, "longer version");
        check(song.score("Artist", "Sample", "Release", 0) < 0, "missing length");
        var duet = new LyricsMatch("Artist, Guest", "Sample", null, 180);
        check(duet.score("Artist", "Sample", null, 180) >= 0, "main artist");
        System.out.println("Lyrics matching OK");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
