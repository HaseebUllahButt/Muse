package dev.player.huddle.core;

import java.util.function.IntToDoubleFunction;

/** The slider position supports older peers. dB is attenuation relative to the output's full scale. */
public record RoomVolume(int step, int max, float db) {
    public static final RoomVolume OFF = new RoomVolume(0, 0);

    public RoomVolume(int step, int max) { this(step, max, Float.NaN); }

    public RoomVolume {
        if (step == 0 || !(db >= -160 && db <= 0)) db = Float.NaN;
    }

    public boolean shared() { return max > 0; }
    public boolean hasDb() { return Float.isFinite(db); }

    public int onScale(int steps) {
        return shared() ? (int) Math.round((double) step * steps / max) : 0;
    }

    /** Use the first step loud enough, then trim only Muse to reach the exact target. Never amplify. */
    public record Match(int step, float trim, boolean calibrated) {}

    public Match match(int steps, IntToDoubleFunction curve) {
        if (step == 0) return new Match(0, 1f, true);
        Match fallback = new Match(onScale(steps), 1f, false);
        if (!hasDb() || curve == null || steps <= 0) return fallback;
        int low = 1, high = steps;
        while (low < high) {
            int mid = low + (high - low) / 2;
            double value = curve.applyAsDouble(mid);
            if (!Double.isFinite(value)) return fallback;
            if (value < db) low = mid + 1;
            else high = mid;
        }
        double at = curve.applyAsDouble(low);
        if (!Double.isFinite(at) || at > 0) return fallback;
        if (at < db) return new Match(low, 1f, false);
        return new Match(low, (float) Math.pow(10, (db - at) / 20), true);
    }

    String encodedDb() { return hasDb() ? Float.toString(db) : ""; }

    Msg message() { return new Msg("volume").put("step", step).put("max", max).put("db", encodedDb()); }

    static RoomVolume read(Msg m) {
        try {
            int step = Integer.parseInt(m.str("step")), max = Integer.parseInt(m.str("max"));
            if (step >= 0 && step <= max && max > 0) {
                float db = m.str("db").isEmpty() ? Float.NaN : Float.parseFloat(m.str("db"));
                return new RoomVolume(step, max, db);
            }
        } catch (NumberFormatException ignored) { }
        return OFF;
    }
}
