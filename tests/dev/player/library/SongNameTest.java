package dev.player.library;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class SongNameTest {
    public static void main(String[] args) {
        check(SongName.label("Song", "A; B").equals("Song | A, B"));
        check(SongName.fileName("Song", "A; B").equals("Song ｜ A, B"));
        check(Arrays.equals(SongName.parse("Song ｜ A, B"), new String[]{"Song", "A, B"}));
        for (String file : new String[]{"Song|Artist", "01 - Artist - Song", "Artist — Song", "Song___Artist(320kbps)"})
            check(Arrays.equals(SongName.fields(file, null, "<unknown>"), new String[]{"Song", "Artist"}));
        check(Arrays.equals(SongName.fields("01 Artist", "Artist - Song", "Artist"), new String[]{"Song", "Artist"}));
        check(Arrays.equals(SongName.fields("download", "Song | Artist", "Artist"), new String[]{"Song", "Artist"}));
        check(Arrays.equals(SongName.fields("download", "Song - Live", "Artist"), new String[]{"Song - Live", "Artist"}));
        String special = SongName.fileName("One: Two?", "A/B");
        check(!special.contains("/") && !special.contains(":") && !special.contains("?"));
        check(Arrays.equals(SongName.parse(special), new String[]{"One: Two?", "A/B"}));
        check(SongName.parse("01 - Old name") == null);
        check(SongName.parse("Show ｜ Season ｜ Episode") == null);
        check(SongName.parse("Title ｜ ") == null);
        String longName = SongName.fileName("🎵".repeat(100), "Artist");
        check(longName.getBytes(StandardCharsets.UTF_8).length <= 236 && longName.endsWith(" ｜ Artist"));
        System.out.println("Song names passed");
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError();
    }
}
