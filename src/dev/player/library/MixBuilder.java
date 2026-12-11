package dev.player.library;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds suggested playlists ("mixes") from how often songs are played one after another. Pure Java, no Android, so
 * it can be tested on a laptop.
 *
 * <p>Input is a directed graph: weight(a -> b) = decayed count of times b followed a and both were listened to.
 * The builder takes the strongest unused pair as a seed, then grows it one song at a time. A candidate joins when
 * its total link to the mix is strong enough; it goes on the end it links to best, so the order follows listening
 * habit. Each song is in at most one mix. Mixes with fewer than MIN_SIZE songs are dropped.
 */
public final class MixBuilder {
    private MixBuilder() {}

    public static final int MIN_SIZE = 5, MAX_SIZE = 30, MAX_MIXES = 8;
    /** A pair must be this strong to seed a mix (about two recent listened transitions). */
    public static final double SEED_MIN = 1.8;
    /** A song joins when its links to the mix add up to this much. */
    public static final double JOIN_MIN = 1.0;

    /** Pair weights halve every 30 days, so old habits fade. */
    public static final double HALF_LIFE_MS = 30.0 * 24 * 3600 * 1000;

    /** A weight after ageMs of decay. */
    public static double decay(double w, long ageMs) { return w * Math.pow(0.5, Math.max(0, ageMs) / HALF_LIFE_MS); }

    /** Song titles and artists, for naming. */
    public interface Info {
        String title(long id);
        String artist(long id);
    }

    /** One suggested mix. */
    public static final class Mix {
        /** Stable id: the seed pair, "a-b" with a < b. Used to dismiss it. */
        public final String key;
        public final String name;
        public final List<Long> songIds;
        /** Average link strength inside the mix; higher = more of a habit. */
        public final double strength;

        Mix(String key, String name, List<Long> songIds, double strength) {
            this.key = key; this.name = name; this.songIds = songIds; this.strength = strength;
        }

        @Override public String toString() { return name + " " + songIds; }
    }

    /**
     * Builds mixes. graph: from -> (to -> weight). valid: songs that still exist (null = all). dismissed: keys to
     * skip. info may be null (names fall back to "Mix 1"...).
     */
    public static List<Mix> build(Map<Long, Map<Long, Double>> graph, Set<Long> valid, Set<String> dismissed, Info info) {
        // undirected strength for clustering, directed for ordering
        HashMap<Long, HashMap<Long, Double>> und = new HashMap<>();
        ArrayList<double[]> edges = new ArrayList<>(); // {a, b, weight} with a < b
        HashMap<String, Double> pairSum = new HashMap<>();
        for (Map.Entry<Long, Map<Long, Double>> e : graph.entrySet()) {
            long a = e.getKey();
            if (valid != null && !valid.contains(a)) continue;
            for (Map.Entry<Long, Double> t : e.getValue().entrySet()) {
                long b = t.getKey();
                double w = t.getValue();
                if (a == b || w <= 0 || (valid != null && !valid.contains(b))) continue;
                und.computeIfAbsent(a, k -> new HashMap<>()).merge(b, w, Double::sum);
                und.computeIfAbsent(b, k -> new HashMap<>()).merge(a, w, Double::sum);
                pairSum.merge(Math.min(a, b) + "-" + Math.max(a, b), w, Double::sum);
            }
        }
        for (Map.Entry<String, Double> p : pairSum.entrySet()) {
            String[] ab = p.getKey().split("-");
            edges.add(new double[] {Long.parseLong(ab[0]), Long.parseLong(ab[1]), p.getValue()});
        }
        edges.sort((x, y) -> Double.compare(y[2], x[2]));

        HashSet<Long> used = new HashSet<>();
        ArrayList<Mix> out = new ArrayList<>();
        for (double[] seed : edges) {
            if (seed[2] < SEED_MIN || out.size() >= MAX_MIXES) break;
            long a = (long) seed[0], b = (long) seed[1];
            String key = a + "-" + b;
            if (used.contains(a) || used.contains(b)) continue;
            // order the seed pair the way it is usually played
            ArrayList<Long> chain = new ArrayList<>();
            if (dir(graph, a, b) >= dir(graph, b, a)) { chain.add(a); chain.add(b); } else { chain.add(b); chain.add(a); }
            HashSet<Long> in = new HashSet<>(chain);
            HashMap<Long, Double> pull = new HashMap<>(); // candidate -> total link to the mix
            for (long m : chain) addPull(und, m, in, used, pull);
            while (chain.size() < MAX_SIZE) {
                long best = -1;
                double bestW = 0;
                for (Map.Entry<Long, Double> c : pull.entrySet()) {
                    if (c.getValue() > bestW || (c.getValue() == bestW && c.getKey() < best)) { bestW = c.getValue(); best = c.getKey(); }
                }
                if (best < 0 || bestW < JOIN_MIN) break;
                pull.remove(best);
                place(graph, chain, best);
                in.add(best);
                addPull(und, best, in, used, pull);
            }
            if (chain.size() < MIN_SIZE) continue;
            if (dismissed != null && dismissed.contains(key)) { used.addAll(chain); continue; }
            used.addAll(chain);
            double inner = 0;
            for (long m : chain) {
                HashMap<Long, Double> n = und.get(m);
                if (n != null) for (Map.Entry<Long, Double> x : n.entrySet()) if (in.contains(x.getKey())) inner += x.getValue();
            }
            double strength = inner / 2 / chain.size();
            out.add(new Mix(key, name(chain, und, in, info, out.size() + 1), Collections.unmodifiableList(chain), strength));
        }
        out.sort((x, y) -> Double.compare(y.strength, x.strength));
        return out;
    }

    private static double dir(Map<Long, Map<Long, Double>> g, long a, long b) {
        Map<Long, Double> m = g.get(a);
        Double w = m == null ? null : m.get(b);
        return w == null ? 0 : w;
    }

    private static void addPull(HashMap<Long, HashMap<Long, Double>> und, long m, Set<Long> in, Set<Long> used,
                                HashMap<Long, Double> pull) {
        HashMap<Long, Double> n = und.get(m);
        if (n == null) return;
        for (Map.Entry<Long, Double> x : n.entrySet()) {
            long c = x.getKey();
            if (in.contains(c) || used.contains(c)) continue;
            pull.merge(c, x.getValue(), Double::sum);
        }
    }

    /** Puts c after the last song or before the first, whichever link is stronger; else next to its best partner. */
    private static void place(Map<Long, Map<Long, Double>> g, List<Long> chain, long c) {
        long first = chain.get(0), last = chain.get(chain.size() - 1);
        double toEnd = dir(g, last, c), toStart = dir(g, c, first);
        if (toEnd > 0 || toStart > 0) {
            if (toStart > toEnd) chain.add(0, c); else chain.add(c);
            return;
        }
        // linked only to a middle song: insert right after the song that leads to it most
        int bestI = chain.size() - 1;
        double bestW = 0;
        for (int i = 0; i < chain.size(); i++) {
            double w = dir(g, chain.get(i), c);
            if (w > bestW) { bestW = w; bestI = i; }
        }
        chain.add(bestI + 1, c);
    }

    /** "<Artist> mix" when one artist has most songs, else "Mix: <title of the most connected song>". */
    static String name(List<Long> chain, HashMap<Long, HashMap<Long, Double>> und, Set<Long> in, Info info, int n) {
        if (info == null) return "Mix " + n;
        HashMap<String, Integer> artists = new HashMap<>();
        for (long id : chain) {
            String a = info.artist(id);
            if (a != null && !a.isEmpty() && !a.equalsIgnoreCase("Unknown artist")) artists.merge(a, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : artists.entrySet()) {
            if (e.getValue() * 10 >= chain.size() * 6) return e.getKey() + " mix";
        }
        long hub = chain.get(0);
        double hubW = -1;
        for (long id : chain) {
            double w = 0;
            HashMap<Long, Double> m = und.get(id);
            if (m != null) for (Map.Entry<Long, Double> x : m.entrySet()) if (in.contains(x.getKey())) w += x.getValue();
            if (w > hubW) { hubW = w; hub = id; }
        }
        String t = info.title(hub);
        return "Mix: " + (t == null || t.isEmpty() ? "Mix " + n : t);
    }
}
