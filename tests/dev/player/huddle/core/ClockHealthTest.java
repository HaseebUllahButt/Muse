package dev.player.huddle.core;

public final class ClockHealthTest {
    private static final long MS = 1_000_000;

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static void probe(ClockSync clock, long send, long trip) {
        long host = (send + 12345 + trip / 2) * MS;
        clock.add(send * MS, host, host, (send + trip) * MS);
    }

    public static void main(String[] args) {
        ClockSync clock = new ClockSync();
        clock.reset(0);
        for (int i = 0; i < 3; i++) probe(clock, i * 100, 8);
        check(clock.canCorrect(210 * MS), "Precise local timing");
        probe(clock, 300, 1200);
        check(clock.canCorrect(1500 * MS), "One late reply");
        check(!clock.canCorrect(2800 * MS) && !clock.degraded(2800 * MS), "Stop stretching before fallback");
        probe(clock, 1800, 5972);
        check(clock.bestRttNs() == 8 * MS && clock.degraded(7772 * MS), "Old fast probes hide a stall");
        check(!clock.canRestart(3000, 7772 * MS), "No restart on stale timing");
        clock.reset(8000 * MS);
        probe(clock, 2000, 10066);
        check(clock.samples() == 0 && clock.degraded(12066 * MS), "Old reply cannot end silence");
        for (int i = 0; i < 12; i++) probe(clock, 12100 + i * 50, 5972);
        check(!clock.ready() && clock.degraded(19000 * MS), "Delayed burst cannot set the clock");
        for (int i = 0; i < 3; i++) probe(clock, 19100 + i * 50, 8);
        check(clock.canCorrect(19210 * MS) && !clock.degraded(19210 * MS), "Local recovery");
        clock.reset(20000 * MS);
        for (int i = 0; i < 12; i++) probe(clock, 20000 + i * 500, 330);
        check(clock.ready() && !clock.degraded(25830 * MS), "Usable internet");
        check(!clock.canCorrect(25830 * MS) && !clock.canRestart(100, 25830 * MS), "Avoid false correction");
        check(clock.canRestart(5000, 25830 * MS), "Follow real seeks");
        System.out.println("Clock delay, silence, recovery and playback checks passed");
    }
}
