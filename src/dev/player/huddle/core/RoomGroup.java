package dev.player.huddle.core;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/** One host session, with a stable library key independent of names and join order. */
public final class RoomGroup {
    public final String key, event, title;
    public final long started;

    static String tag(String id) {
        return UUID.nameUUIDFromBytes(("muse-group:" + id).getBytes(StandardCharsets.UTF_8)).toString();
    }

    RoomGroup(String event, long started, Map<String, String> people) {
        this(tag(String.join(",", new java.util.TreeSet<>(people.keySet()))), event, started,
                String.join(" · ", people.values()));
    }

    private RoomGroup(String key, String event, long started, String title) {
        this.key = key;
        this.event = event;
        this.started = started;
        this.title = title;
    }

    Msg message() {
        return new Msg("group").put("group", key).put("event", event).put("started", started).put("title", title);
    }

    static RoomGroup read(Msg m) {
        try {
            String title = m.str("title").replaceAll("[\\p{Cc}]", "").trim();
            if (title.isEmpty() || title.length() > 2048 || m.lng("started") <= 0) return null;
            return new RoomGroup(UUID.fromString(m.str("group")).toString(), UUID.fromString(m.str("event")).toString(),
                    m.lng("started"), title);
        } catch (IllegalArgumentException e) { return null; }
    }
}
