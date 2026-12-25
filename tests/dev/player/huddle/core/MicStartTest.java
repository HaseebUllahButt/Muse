package dev.player.huddle.core;

public final class MicStartTest {
    private static MicStart run(int saved, long... opens) {
        MicStart m = new MicStart(saved);
        for (long ms : opens) m.opened(m.plain(), ms);
        return m;
    }
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] a) {
        check(!run(0, 105, 62, 127, 87).plain(), "Normal phone lost echo cancelling");
        check(!run(0, 300, 90, 300, 90).plain(), "One busy moment changed the microphone");
        check(run(0, 309, 400).plain(), "Slow phone kept its slow start");
        check(run(0, 309, 400, 80, 300, 80, 300).plain(), "One busy moment undid the fix");
        MicStart back = run(0, 309, 400, 350, 390);
        check(!back.plain(), "Plain microphone kept although it is no faster");
        for (int i = 0; i < 5; i++) back.opened(false, 400);
        check(!back.plain(), "Choice keeps changing");
        MicStart m = new MicStart(0);
        check(new MicStart(m.opened(false, 300)).opened(false, 300) == 2, "Choice lost after a restart");
        check(m.opened(true, 900) == 1, "Late result of the other microphone counted");
        check(!new MicStart(99).plain(), "Bad saved value");
        System.out.println("Microphone start: normal, slow, busy moment and return passed");
    }
}
