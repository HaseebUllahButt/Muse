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
        for (String song : new String[]{"Beparwah", "Pyaar Mein"}) {
            String raw = "Murtaza Qizilbash ｜ " + song + " ｜ Official Audio";
            String[] fields = SongName.fields(raw, raw.replace('｜', '|'), "Murtaza Qizilbash");
            check(Arrays.equals(fields, new String[]{song, "Murtaza Qizilbash"}));
            String name = SongName.newFileName(raw + ".opus", fields[0], fields[1]);
            check(name.equals(song + " ｜ Murtaza Qizilbash.opus"));
            check(SongName.newFileName(name, fields[0], fields[1]) == null);
        }
        check(SongName.newFileName("Agnee - Shaam Tanha.opus", "Shaam Tanha", "Agnee").equals("Shaam Tanha ｜ Agnee.opus"));
        check(SongName.newFileName("demo.mp3", "demo", "Unknown artist") == null);
        check(SongName.newFileName("demo.mp3", "One | Two | Three", "Artist") == null);
        check(Arrays.equals(SongName.fields("Artist | Song", "Song", "Artist"), new String[]{"Song", "Artist"}));
        check(Arrays.equals(SongName.fields("download", "Artist - Song (Live) [Official Video]", "Artist"),
                new String[]{"Song (Live)", "Artist"}));
        check(Arrays.equals(SongName.fields("Title ｜ Artist", "Uploader | Video", "Title"), new String[]{"Title", "Artist"}));
        check(!SongName.fromTags("Artist - Song", "Artist - Song", "<unknown>"));
        check(!SongName.fromTags("Artist - Song", "Artist - Song", "Artist"));
        check(!SongName.fromTags("Artist - Song", null, "Artist"));
        check(!SongName.fromTags("track01", "Song", "<unknown>"));
        check(SongName.fromTags("track01", "Song", "Artist"));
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
