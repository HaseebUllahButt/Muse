package dev.player.huddle;

import dev.player.huddle.core.TrackInfo;
import dev.player.library.Song;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Finds the same file, or a copy saved from a Huddle. Another encoding or release with the same name
 * can start up to a few hundred milliseconds apart, so it can never stay in sync. */
final class SongIndex {
    final List<Song> source;
    private final HashMap<String, Song> exact = new HashMap<>();

    SongIndex(List<Song> songs, Map<String, ?> originals) {
        source = songs;
        for (Song song : songs) {
            if (song.size <= 0) continue;
            exact.put(TrackInfo.keyFor(song.size, song.duration, song.title, song.artist), song);
            Object original = originals.get(SongMatch.localId(song.id, song.size));
            if (original instanceof String) exact.putIfAbsent((String) original, song);
        }
    }

    Song find(TrackInfo t) {
        Song hit = exact.get(t.key);
        return hit != null && new File(hit.path).length() == hit.size ? hit : null;
    }
}
