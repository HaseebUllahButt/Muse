package dev.player.huddle.core;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/** One join at a time. Keep other verified routes until a host answers the join.
 * All callbacks run on the session thread. */
public final class RouteRace {
    public enum Path { LAN, DIRECT, INTERNET }
    private final ArrayDeque<Consumer<Runnable>> local = new ArrayDeque<>();
    private Consumer<Runnable> direct, internet;
    private int remaining;
    private boolean dialing, closed, graceOver, waitingDirect, directLate, expired;
    private final Runnable fallback;

    public RouteRace(int probes, Runnable fallback) {
        remaining = probes;
        this.fallback = fallback;
    }

    /** Private details mean the host is close. Direct has its own radio timeout, and the
     * internet waits for it until endDirectWait. Only expire the short network checks here. */
    public void detailsReady(int count, boolean includesDirect) {
        if (closed || remaining == 0) return;
        waitingDirect = includesDirect;
        remaining += count - 1;
        select();
    }

    /** A null dial means this probe failed. The dial calls its argument only on failure. */
    public void result(Path path, Consumer<Runnable> dial) {
        if (closed || remaining == 0) return;
        if (expired && path != Path.DIRECT) return;
        if (path == Path.DIRECT) waitingDirect = false;
        Diag.log("route", path + (dial == null ? " probe failed" : " reachable"));
        remaining--;
        if (dial != null) {
            switch (path) {
                case LAN -> local.addLast(dial);
                case DIRECT -> direct = dial;
                case INTERNET -> internet = dial;
            }
        }
        select();
    }

    public void endGrace() { graceOver = true; select(); }
    /** Direct took too long. A ready internet link may join now, and Direct can still replace it. */
    public void endDirectWait() { directLate = true; select(); }
    public void expire() {
        expired = true;
        int pending = waitingDirect ? 1 : 0;
        if (!closed && remaining > pending) Diag.log("route", "probe timeout remaining=" + (remaining - pending));
        remaining = pending;
        select();
    }
    public void close() { closed = true; }

    private void select() {
        if (closed || dialing) return;
        Consumer<Runnable> next = local.pollFirst();
        if (next == null && remaining != 0 && !graceOver) return;
        if (next == null && direct != null) { next = direct; direct = null; }
        if (next == null && internet != null && (!waitingDirect || directLate)) { next = internet; internet = null; }
        if (next == null) {
            if (remaining == 0) { closed = true; fallback.run(); }
            return;
        }
        dialing = true;
        next.accept(() -> { dialing = false; select(); });
    }
}
