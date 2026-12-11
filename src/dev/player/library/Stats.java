package dev.player.library;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Play counts, last-played times and star ratings per song id. Thread-safe enough for UI use. */
public final class Stats {
    private static Stats instance;
    private final SharedPreferences p;

    private Stats(Context c) { p = c.getApplicationContext().getSharedPreferences("stats", Context.MODE_PRIVATE); }

    public static synchronized Stats get(Context c) {
        if (instance == null) instance = new Stats(c);
        return instance;
    }

    /** Call once per song when it has played past half its length or 30 s. */
    public void onPlayed(long songId) {
        p.edit().putInt("c" + songId, count(songId) + 1).putLong("l" + songId, System.currentTimeMillis()).apply();
    }

    public int count(long songId) { return p.getInt("c" + songId, 0); }
    public long lastPlayed(long songId) { return p.getLong("l" + songId, 0); }
    /** 0 (none) to 5 stars. */
    public int rating(long songId) { return p.getInt("r" + songId, 0); }
    public void setRating(long songId, int stars) { p.edit().putInt("r" + songId, Math.max(0, Math.min(5, stars))).apply(); }

    /** Song ids, highest play count first. */
    public List<Long> mostPlayed(int limit) { return top('c', limit); }
    /** Song ids, most recently played first. */
    public List<Long> recentlyPlayed(int limit) { return top('l', limit); }
    /** Song ids with a rating, best first. */
    public List<Long> topRated(int limit) { return top('r', limit); }

    private List<Long> top(char kind, int limit) {
        List<long[]> rows = new ArrayList<>();
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            String k = e.getKey();
            if (k.isEmpty() || k.charAt(0) != kind) continue;
            long v = ((Number) e.getValue()).longValue();
            if (v <= 0) continue;
            try { rows.add(new long[] {Long.parseLong(k.substring(1)), v}); } catch (NumberFormatException ignored) { }
        }
        Collections.sort(rows, (a, b) -> Long.compare(b[1], a[1]));
        List<Long> out = new ArrayList<>();
        for (int i = 0; i < rows.size() && i < limit; i++) out.add(rows.get(i)[0]);
        return out;
    }
}
