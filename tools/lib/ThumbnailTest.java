package dev.player.library;

/** Cache identity must survive a reload, but not a file change or a reused MediaStore id. */
public class ThumbnailTest {
    private static String key(String path, long size, long modified, long generation) {
        return new Song(7, "Song", "Artist", "Album", "", "", 90000, 1, 2026, 1,
                path, 1, 1, size, 320000, "audio/mpeg", modified, generation).artKey;
    }

    public static void main(String[] args) {
        String path = "/Music/Song.mp3";
        String original = key(path, 100, 20, 3);
        if (!original.equals(key(path, 100, 20, 3))
                || original.equals(key(path, 101, 20, 3))
                || original.equals(key(path, 100, 21, 3))
                || original.equals(key(path, 100, 20, 4))
                || original.equals(key("/Other/Song.mp3", 100, 20, 3)))
            throw new AssertionError("Incorrect thumbnail identity");
        if (!ThumbnailCache.supports(144) || ThumbnailCache.supports(512))
            throw new AssertionError("Full covers must use the original image");
        System.out.println("Thumbnail identity and size checks passed");
    }
}
