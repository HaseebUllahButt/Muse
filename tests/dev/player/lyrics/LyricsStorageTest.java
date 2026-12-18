package dev.player.lyrics;

import java.nio.file.Files;
import java.nio.file.Path;

public final class LyricsStorageTest {
    private static final String TEXT = "[offset:200]\n[00:02.45]One <00:03.20>二\n";

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("muse-lyrics");
        try {
            Path audio = Files.createFile(root.resolve("A.song.mp3"));
            Path file = root.resolve("A.song.lrc");
            LyricsFile.save(audio.toString(), TEXT);
            check(Files.readString(file).equals(TEXT), "preserve word timing and accents");
            LyricsFile.save(audio.toString(), "other");
            check(Files.readString(file).equals(TEXT), "keep existing lyrics");
            Path upper = Files.move(file, root.resolve("A.song.LRC"));
            check(LyricsFile.find(audio.toString()).equals(upper.toFile()), "find upper case lyrics");
            Files.writeString(upper, "");
            LyricsFile.save(audio.toString(), TEXT);
            check(Files.size(upper) == 0 && !Files.exists(file), "protect empty files too");
            LyricsFile.save(root.resolve("missing.mp3").toString(), TEXT);
            check(!Files.exists(root.resolve("missing.lrc")), "skip removed songs");

            LyricsCache cache = new LyricsCache(root.toFile());
            String key = LyricsCache.key("A", "B", null, 180);
            cache.put(key, LyricsCache.FOUND, TEXT);
            cache.put(key, LyricsCache.NONE, null);
            cache.put("shared-song", LyricsCache.FOUND, TEXT);
            Path dir = root.resolve("lyrics");
            Files.writeString(dir.resolve("old"), "found\n1\n" + TEXT);
            for (int i = 0; i < 2000; i++) Files.writeString(dir.resolve("status" + i), "none\n1\n");
            cache.put("miss", LyricsCache.NONE, null);
            cache = new LyricsCache(root.toFile());
            check(TEXT.equals(cache.get(key).text), "keep lyrics after failed search and restart");
            check(TEXT.equals(cache.get("shared-song").text), "keep Huddle lyrics");
            check(TEXT.equals(cache.get("old").text), "keep earlier downloads");
            System.out.println("Lyrics storage OK");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
