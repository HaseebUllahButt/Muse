package dev.player.huddle.core;

import static dev.player.huddle.core.RouteRace.Path.*;

public final class JoinRaceTest {
    public static void main(String[] args) {
        StringBuilder order = new StringBuilder();
        RouteRace early = new RouteRace(2, () -> order.append("fallback"));
        early.result(LAN, fail -> { order.append("wifi "); fail.run(); });
        if (!order.toString().equals("wifi ")) throw new AssertionError(order);
        early.detailsReady(2, true);
        early.result(INTERNET, fail -> order.append("internet"));
        early.result(DIRECT, fail -> { order.append("direct "); fail.run(); });
        if (!order.toString().equals("wifi direct internet")) throw new AssertionError(order);

        order.setLength(0);
        RouteRace empty = new RouteRace(2, () -> order.append("fallback"));
        empty.detailsReady(0, false);
        empty.result(LAN, fail -> { order.append("wifi "); fail.run(); });
        empty.expire();
        if (!order.toString().equals("wifi fallback")) throw new AssertionError(order);

        // Two failed Wi-Fi addresses, no internet, and Direct still scanning at 1.85 s.
        order.setLength(0);
        RouteRace late = new RouteRace(1, () -> order.append("bluetooth"));
        late.detailsReady(4, true);
        late.endGrace();
        late.result(LAN, null);
        late.result(LAN, null);
        late.result(INTERNET, null);
        late.expire();
        if (!order.isEmpty()) throw new AssertionError(order);
        late.result(DIRECT, fail -> order.append("direct"));
        if (!order.toString().equals("direct")) throw new AssertionError(order);

        order.setLength(0);
        RouteRace unavailable = new RouteRace(1, () -> order.append("bluetooth"));
        unavailable.detailsReady(2, true);
        unavailable.expire();
        unavailable.result(LAN, fail -> order.append("stale"));
        if (!order.isEmpty()) throw new AssertionError(order);
        unavailable.result(DIRECT, null);
        unavailable.expire();
        if (!order.toString().equals("bluetooth")) throw new AssertionError(order);

        // Two phones close together, no shared Wi-Fi. The internet answers first and must wait for Direct.
        order.setLength(0);
        RouteRace near = new RouteRace(1, () -> order.append("bluetooth"));
        near.detailsReady(2, true);
        near.result(INTERNET, fail -> order.append("internet"));
        near.endGrace();
        near.expire();
        if (!order.isEmpty()) throw new AssertionError(order);
        near.result(DIRECT, fail -> { order.append("direct "); fail.run(); });
        if (!order.toString().equals("direct internet")) throw new AssertionError(order);

        // Direct never answers, or fails at once. A ready internet link must still join.
        for (boolean failed : new boolean[]{false, true}) {
            order.setLength(0);
            RouteRace stuck = new RouteRace(1, () -> order.append("bluetooth"));
            stuck.detailsReady(2, true);
            stuck.result(INTERNET, fail -> order.append("internet"));
            stuck.endGrace();
            if (failed) stuck.result(DIRECT, null); else stuck.endDirectWait();
            if (!order.toString().equals("internet")) throw new AssertionError(order);
        }
        System.out.println("JoinRaceTest passed");
    }
}
