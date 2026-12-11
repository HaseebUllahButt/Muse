import dev.player.library.MixBuilder;

import java.util.*;

/** Laptop test for MixBuilder with fake listening history. Run: tools/lib/test.sh */
public class MixTest {
    static int fails;
    static final long DAY = 24L * 3600 * 1000;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) fails++;
    }

    /** Fake history: stored weight + last time, updated like Stats.onTransition. */
    static final class History {
        final Map<String, double[]> pairs = new HashMap<>();
        void play(long a, long b, boolean listened, long now) {
            String k = a + ">" + b;
            double[] v = pairs.get(k);
            double w = v == null ? 0 : MixBuilder.decay(v[0], now - (long) v[1]);
            w += listened ? 1 : -0.5;
            if (w <= 0.05) pairs.remove(k); else pairs.put(k, new double[] {w, now});
        }
        Map<Long, Map<Long, Double>> graph(long now) {
            Map<Long, Map<Long, Double>> g = new HashMap<>();
            for (Map.Entry<String, double[]> e : pairs.entrySet()) {
                String[] ab = e.getKey().split(">");
                double w = MixBuilder.decay(e.getValue()[0], now - (long) e.getValue()[1]);
                if (w > 0.05) g.computeIfAbsent(Long.parseLong(ab[0]), x -> new HashMap<>()).put(Long.parseLong(ab[1]), w);
            }
            return g;
        }
        void session(long[] songs, long now) { for (int i = 0; i + 1 < songs.length; i++) play(songs[i], songs[i + 1], true, now); }
    }

    static long[] range(long from, long to) {
        long[] r = new long[(int) (to - from + 1)];
        for (int i = 0; i < r.length; i++) r[i] = from + i;
        return r;
    }

    static final MixBuilder.Info INFO = new MixBuilder.Info() {
        public String title(long id) { return "Song " + id; }
        public String artist(long id) { return id >= 20 && id < 30 ? "Abida" : "Artist " + id; }
    };

    static Set<Long> set(List<Long> l) { return new HashSet<>(l); }

    public static void main(String[] a) {
        Random rnd = new Random(7);
        long now = 400 * DAY;

        System.out.println("1. two habits plus random noise");
        History h = new History();
        for (int day = 0; day < 20; day++) {
            long t = now - (20 - day) * DAY;
            h.session(range(1, 8), t);                  // habit A: 1..8 in order
            if (day % 2 == 0) h.session(range(20, 26), t); // habit B: 20..26, every other day
            long[] noise = new long[15];
            for (int i = 0; i < noise.length; i++) noise[i] = 100 + rnd.nextInt(200);
            h.session(noise, t);                          // shuffle noise over 200 songs
        }
        List<MixBuilder.Mix> mixes = MixBuilder.build(h.graph(now), null, null, INFO);
        System.out.println("     " + mixes);
        check(mixes.size() == 2, "exactly two mixes");
        check(mixes.size() > 0 && set(mixes.get(0).songIds).equals(set(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L))), "strongest mix is habit A");
        check(mixes.size() > 0 && mixes.get(0).songIds.equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L)), "habit A keeps play order");
        check(mixes.size() > 1 && set(mixes.get(1).songIds).equals(set(List.of(20L, 21L, 22L, 23L, 24L, 25L, 26L))), "second mix is habit B");
        check(mixes.size() > 1 && mixes.get(1).name.equals("Abida mix"), "one-artist mix is named after the artist");
        check(mixes.size() > 0 && mixes.get(0).name.startsWith("Mix: Song "), "mixed-artist mix is named after a song");

        System.out.println("2. every pair heard once: nothing suggested");
        History once = new History();
        once.session(range(1, 40), now);
        check(MixBuilder.build(once.graph(now), null, null, INFO).isEmpty(), "no mixes from one listen");

        System.out.println("3. dismissed mix stays hidden, others still shown");
        Set<String> dismissed = new HashSet<>();
        dismissed.add(mixes.get(0).key);
        List<MixBuilder.Mix> after = MixBuilder.build(h.graph(now), null, dismissed, INFO);
        check(after.size() == 1 && set(after.get(0).songIds).contains(20L), "only habit B left");

        System.out.println("4. deleted songs are left out");
        Set<Long> valid = new HashSet<>();
        for (long i = 1; i <= 300; i++) valid.add(i);
        valid.remove(4L);
        List<MixBuilder.Mix> v = MixBuilder.build(h.graph(now), valid, null, INFO);
        System.out.println("     " + v);
        boolean has4 = false;
        for (MixBuilder.Mix m : v) has4 |= m.songIds.contains(4L);
        check(!has4, "deleted song 4 is in no mix");
        check(v.size() == 1 && v.get(0).songIds.contains(20L), "habit A splits into parts under 5 songs, so only B is left");
        valid.add(4L);
        valid.remove(150L);
        List<MixBuilder.Mix> v2 = MixBuilder.build(h.graph(now), valid, null, INFO);
        check(v2.size() == 2, "removing an unrelated song changes nothing");

        System.out.println("5. long habit is capped at 30 songs");
        History lng = new History();
        for (int d = 0; d < 5; d++) lng.session(range(1, 60), now - d * DAY);
        List<MixBuilder.Mix> l = MixBuilder.build(lng.graph(now), null, null, INFO);
        check(!l.isEmpty() && l.get(0).songIds.size() == MixBuilder.MAX_SIZE, "first mix has 30 songs");
        int total = 0;
        Set<Long> seen = new HashSet<>();
        boolean overlap = false;
        for (MixBuilder.Mix m : l) { total += m.songIds.size(); for (long id : m.songIds) overlap |= !seen.add(id); }
        check(!overlap, "no song in two mixes");
        check(l.size() == 2 && total == 60, "the rest forms a second mix (" + l.size() + " mixes, " + total + " songs)");

        System.out.println("6. old habits fade");
        History old = new History();
        for (int d = 0; d < 6; d++) old.session(range(1, 8), now - 200 * DAY - d * DAY);
        for (int d = 0; d < 6; d++) old.session(range(40, 47), now - d * DAY);
        List<MixBuilder.Mix> o = MixBuilder.build(old.graph(now), null, null, INFO);
        check(o.size() == 1 && o.get(0).songIds.contains(40L), "only the recent habit is suggested");

        System.out.println("7. skips weaken a pair");
        History sk = new History();
        for (int d = 0; d < 3; d++) sk.session(range(1, 6), now - d * DAY);
        for (int d = 0; d < 6; d++) for (long i = 1; i < 6; i++) sk.play(i, i + 1, false, now);
        check(MixBuilder.build(sk.graph(now), null, null, INFO).isEmpty(), "skipped chain is not suggested");

        System.out.println("8. a cluster played in varying order still forms one mix");
        History cl = new History();
        List<Long> songs = new ArrayList<>(List.of(60L, 61L, 62L, 63L, 64L, 65L));
        for (int d = 0; d < 30; d++) {
            Collections.shuffle(songs, rnd);
            long[] s = new long[songs.size()];
            for (int i = 0; i < s.length; i++) s[i] = songs.get(i);
            cl.session(s, now - d * DAY);
        }
        List<MixBuilder.Mix> c = MixBuilder.build(cl.graph(now), null, null, INFO);
        check(c.size() == 1 && set(c.get(0).songIds).equals(set(songs)), "one mix of all six");

        System.out.println("9. empty history");
        check(MixBuilder.build(new HashMap<>(), null, null, INFO).isEmpty(), "no mixes, no crash");

        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
