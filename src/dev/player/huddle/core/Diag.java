package dev.player.huddle.core;

/**
 * One call for diagnostic events from any Huddle or player code. Plain Java, so core
 * classes and laptop tests can call it. The app installs a sink that keeps a log file.
 * Never pass keys, invite secrets or access tokens. A call must never throw.
 */
public final class Diag {
    private Diag() {}

    public interface Sink { void write(long wallMs, String area, String text); }

    private static volatile Sink sink;

    public static void setSink(Sink s) { sink = s; }

    public static void log(String area, String text) {
        Sink s = sink;
        if (s == null) return;
        try { s.write(System.currentTimeMillis(), area, text); }
        catch (RuntimeException ignored) { /* Logging must not break the caller. */ }
    }

    public static void log(String area, String text, Throwable t) {
        if (sink == null) return;
        log(area, text + ": " + t);
    }
}
