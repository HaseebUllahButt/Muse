package dev.player.huddle;

import dev.player.huddle.core.TrackInfo;
import dev.player.library.Song;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fast exact lookup first. A different encoding may still be the same recording. */
final class SongIndex {
    final List<Song> source;
    private final HashMap<String, Song> exact = new HashMap<>();
    private final HashMap<String, List<Song>> names = new HashMap<>();

    SongIndex(List<Song> songs, Map<String, ?> originals) {
        source = songs;
        for (Song song : songs) {
            if (song.size <= 0) continue;
            exact.put(TrackInfo.keyFor(song.size, song.duration, song.title, song.artist), song);
            Object original = originals.get(SongMatch.localId(song.id, song.size));
            if (original instanceof String) exact.putIfAbsent((String) original, song);
            String key = SongMatch.key(song.title, song.artist);
            if (key != null) names.computeIfAbsent(key, k -> new ArrayList<>()).add(song);
        }
    }

    Song find(TrackInfo t) {
        Song hit = exact.get(t.key);
        if (hit != null && new File(hit.path).length() == hit.size) return hit;
        List<Song> candidates = names.get(SongMatch.key(t.title, t.artist));
        if (candidates == null) return null;
        for (Song song : candidates)
            if (SongMatch.sameLength(t.durationMs, song.duration) && new File(song.path).length() == song.size)
                return song;
        return null;
    }
}
