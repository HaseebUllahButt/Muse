package dev.player.huddle.core;

import static dev.player.huddle.core.RouteRace.Path.*;

public final class JoinRaceTest {
    public static void main(String[] args) {
        StringBuilder order = new StringBuilder();
        RouteRace early = new RouteRace(2, () -> order.append("fallback"));
        early.result(LAN, fail -> { order.append("wifi "); fail.run(); });
        if (!order.toString().equals("wifi ")) throw new AssertionError(order);
        early.detailsReady(2);
        early.result(INTERNET, fail -> order.append("internet"));
        early.result(DIRECT, fail -> { order.append("direct "); fail.run(); });
        if (!order.toString().equals("wifi direct internet")) throw new AssertionError(order);

        order.setLength(0);
        RouteRace empty = new RouteRace(2, () -> order.append("fallback"));
        empty.detailsReady(0);
        empty.result(LAN, fail -> { order.append("wifi "); fail.run(); });
        empty.expire();
        if (!order.toString().equals("wifi fallback")) throw new AssertionError(order);
        System.out.println("JoinRaceTest passed");
    }
}
