package dev.player.library;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Play counts, last-played times and star ratings per song id. Thread-safe enough for UI use. */
public final class Stats {
    private static Stats instance;
    private final SharedPreferences p, pairs;
    private final ArrayList<Runnable> listeners = new ArrayList<>();

    /** Most pairs kept; the weakest are dropped beyond this. */
    private static final int MAX_PAIRS = 4000;
    /** Liked ids, newest first, kept until a like changes; the home page reads it on every refresh. */
    private List<Long> liked;
    /** Number of pairs, counted once and then kept up to date, so a song change does not copy them all. */
    private int pairCount = -1;

    private Stats(Context c) {
        p = c.getApplicationContext().getSharedPreferences("stats", Context.MODE_PRIVATE);
        pairs = c.getApplicationContext().getSharedPreferences("stats_pairs", Context.MODE_PRIVATE);
    }

    /** Runs r (main thread) after likes change. */
    public void addListener(Runnable r) { if (!listeners.contains(r)) listeners.add(r); }

    public void removeListener(Runnable r) { listeners.remove(r); }

    private void changed() { for (Runnable r : new ArrayList<>(listeners)) r.run(); }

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

    // ---- liked songs ----

    /** True if the song is liked. */
    public boolean isLiked(long songId) { return p.getLong("k" + songId, 0) > 0; }

    /** Likes or unlikes a song. */
    public void setLiked(long songId, boolean liked) {
        if (liked == isLiked(songId)) return;
        if (liked) p.edit().putLong("k" + songId, System.currentTimeMillis()).apply();
        else p.edit().remove("k" + songId).apply();
        synchronized (this) { this.liked = null; }
        changed();
    }

    /** Liked song ids, newest like first. */
    public synchronized List<Long> liked() {
        if (liked == null) liked = Collections.unmodifiableList(top('k', Integer.MAX_VALUE));
        return liked;
    }

    // ---- song to song transitions (for suggested mixes) ----

    /**
     * Records that toId played right after fromId. listened = the first song played past half (or 30 s) and the
     * second was not skipped within 10 s; a skip weakens the pair instead. Songs outside the library are ignored.
     */
    public synchronized void onTransition(long fromId, long toId, boolean listened) {
        if (fromId < 0 || toId < 0 || fromId == toId) return;
        long now = System.currentTimeMillis();
        String k = fromId + ">" + toId;
        double w = decayed(pairs.getString(k, null), now) + (listened ? 1.0 : -0.5);
        if (pairCount < 0) pairCount = pairs.getAll().size();
        boolean had = pairs.contains(k);
        SharedPreferences.Editor e = pairs.edit();
        if (w <= 0.05) { e.remove(k); if (had) pairCount--; }
        else { e.putString(k, w + "@" + now); if (!had) pairCount++; }
        e.apply();
        if (listened && pairCount > MAX_PAIRS) prune(now);
    }

    /** Current weights: from -> (to -> decayed weight). */
    public Map<Long, Map<Long, Double>> transitions() {
        long now = System.currentTimeMillis();
        HashMap<Long, Map<Long, Double>> g = new HashMap<>();
        for (Map.Entry<String, ?> e : pairs.getAll().entrySet()) {
            String k = e.getKey();
            int gt = k.indexOf('>');
            if (gt <= 0 || !(e.getValue() instanceof String)) continue;
            try {
                long a = Long.parseLong(k.substring(0, gt)), b = Long.parseLong(k.substring(gt + 1));
                double w = decayed((String) e.getValue(), now);
                if (w > 0.05) g.computeIfAbsent(a, x -> new HashMap<>()).put(b, w);
            } catch (NumberFormatException ignored) { }
        }
        return g;
    }

    /** Suggested mixes from listening habits, strongest first. valid = ids that still exist. */
    public List<MixBuilder.Mix> suggestedMixes(Set<Long> valid, MixBuilder.Info info) {
        return MixBuilder.build(transitions(), valid, dismissedMixes(), info);
    }

    /** Hides a suggested mix for good. */
    public void dismissMix(String key) {
        HashSet<String> d = new HashSet<>(dismissedMixes());
        d.add(key);
        p.edit().putStringSet("dismissed_mixes", d).apply();
        changed();
    }

    private Set<String> dismissedMixes() { return p.getStringSet("dismissed_mixes", Collections.emptySet()); }

    /** Weight stored as "w@timeMs", decayed to now. */
    static double decayed(String v, long now) {
        if (v == null) return 0;
        int at = v.indexOf('@');
        if (at <= 0) return 0;
        try {
            return MixBuilder.decay(Double.parseDouble(v.substring(0, at)), now - Long.parseLong(v.substring(at + 1)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void prune(long now) {
        ArrayList<Map.Entry<String, Double>> all = new ArrayList<>();
        for (Map.Entry<String, ?> e : pairs.getAll().entrySet()) {
            if (e.getValue() instanceof String) all.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), decayed((String) e.getValue(), now)));
        }
        all.sort((x, y) -> Double.compare(x.getValue(), y.getValue()));
        SharedPreferences.Editor ed = pairs.edit();
        for (int i = 0; i < all.size() - MAX_PAIRS * 3 / 4; i++) ed.remove(all.get(i).getKey());
        ed.apply();
        pairCount = Math.min(all.size(), MAX_PAIRS * 3 / 4);
    }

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
            if (!(e.getValue() instanceof Number)) continue;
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
