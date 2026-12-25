package dev.player.huddle.core;

public final class HostTimeTest {
    private static final long MS = 1_000_000L;
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] a) {
        HostTime t = new HostTime();
        // Start planned for a later moment, then normal drift that the room follows.
        t.set("s", 10_000_000, 1000 * MS);
        check(t.positionUs(900 * MS) == 9_900_000, "Planned start");
        check(t.share("s", 11_003_000, 2000 * MS) == 11_003_000 && !t.slipped(), "Drift was held back");
        // The microphone opens and the host's speaker stops for 270 ms. The room must not hear of it.
        check(t.share("s", 11_733_000, 3000 * MS) == 12_003_000, "Room followed a slip");
        check(!t.mustCatchUp(3000 * MS), "One reading moved the music");
        check(t.share("s", 11_983_000, 3250 * MS) == 12_253_000 && t.mustCatchUp(3250 * MS), "Slip not confirmed");
        check(t.timeAt(13_253_000) == 4250 * MS, "Wrong moment to join again");
        t.catchingUp(3250 * MS);
        check(t.share("s", 13_503_500, 4500 * MS) == 13_503_500 && !t.slipped(), "Not back in time");
        // One odd reading passes without a restart.
        check(t.share("s", 14_300_000, 5500 * MS) == 14_503_500, "Odd reading shared");
        check(t.share("s", 14_753_500, 5750 * MS) == 14_753_500 && !t.mustCatchUp(5750 * MS), "Odd reading kept");
        // Jumps, long stops and other songs set the time at once.
        check(t.share("s", 60_000_000, 6750 * MS) == 60_000_000, "Jump held back");
        check(t.share("n", 0, 7750 * MS) == 0, "New song held back");
        // A speaker that never settles leads the room again instead of restarting for ever.
        long now = 8000 * MS, pos = 250_000;
        int restarts = 0;
        for (int i = 0; i < 40; i++, now += 250 * MS, pos += 250_000) {
            long place = pos - 300_000L * (i % 8 + 1);
            if (t.share("n", place, now) == place) continue;
            if (t.mustCatchUp(now)) { t.catchingUp(now); restarts++; }
        }
        check(restarts <= 4, "Too many restarts: " + restarts);

        Voice.Fresh f = new Voice.Fresh();
        for (int i = 0; i < 50; i++) check(f.accept(i * 20, 90_000 + i * 20), "Fresh speech dropped");
        check(f.accept(1000, 92_200), "Normal radio gap dropped");         // 1.2 s late
        int heard = 0;
        for (int i = 0; i < 100; i++) if (f.accept(1000 + i * 20, 92_000 + i * 1000)) heard++;
        check(heard < 4, "Old speech played: " + heard);
        check(f.accept(500, 400_000), "Speaker never heard again");
        System.out.println("Host slip, drift, jumps, restart limit and late speech passed");
    }
}
