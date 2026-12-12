package dev.player.library;

import java.util.ArrayList;
import java.util.List;

public class SharedOrderTest {
    private static Song song(long id, long added, String title) {
        return new Song(id, title, "Artist", "", "", "", 90000, 0, 0, added,
                "/Music/Shared/" + title + ".opus", 0, 0, 1234, 0, "audio/opus", 0, 0);
    }

    public static void main(String[] args) {
        Song first = song(7, 100, "Zulu"), second = song(8, 100, "Alpha"), last = song(9, 101, "Bravo");
        List<Song> songs = new ArrayList<>(List.of(last, second, first));
        Folder shared = new Folder("/Music/Haseeb", new ArrayList<>(songs), true, "Haseeb");
        Folder files = new Folder("/Music/Haseeb", new ArrayList<>(songs), true, null);
        Folder other = new Folder("/Music/Other", new ArrayList<>(List.of(last, second)), true, "Other");
        Folder local = new Folder("/Music/Local", new ArrayList<>(songs), false, null);
        if (!shared.songs.equals(List.of(first, second, last)) || !files.songs.equals(shared.songs)
                || !other.songs.equals(List.of(second, last))) throw new AssertionError("Shared songs out of order");
        if (!local.songs.equals(List.of(second, last, first))) throw new AssertionError("Local file order");
        songs.sort(Sort.DATE_ADDED);
        if (songs.get(0) != last) throw new AssertionError("Recently added must stay newest first");
        System.out.println("Shared song order checks passed");
    }
}
