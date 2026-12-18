package dev.player.huddle.core;

/** Send the host's actual step so phones with different scales only round once. */
public record RoomVolume(int step, int max) {
    public static final RoomVolume OFF = new RoomVolume(0, 0);

    public boolean shared() { return max > 0; }

    public int onScale(int steps) {
        return shared() ? (int) Math.round((double) step * steps / max) : 0;
    }

    Msg message() { return new Msg("volume").put("step", step).put("max", max); }

    static RoomVolume read(Msg m) {
        try {
            int step = Integer.parseInt(m.str("step")), max = Integer.parseInt(m.str("max"));
            if (step >= 0 && step <= max && max > 0) return new RoomVolume(step, max);
        } catch (NumberFormatException ignored) { }
        return OFF;
    }
}
