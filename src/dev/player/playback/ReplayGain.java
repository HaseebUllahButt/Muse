package dev.player.playback;

import dev.player.tags.Tags;

/**
 * ReplayGain maths. Off, track or album gain from the file's tags (album falls back to track and
 * back), a preamp for files without tags, and no clipping: the gain never pushes the tagged peak
 * above full scale. Quiet songs are raised through the effect's headroom with the limiter on.
 */
final class ReplayGain {
    private ReplayGain() {}

    static final int OFF = 0, TRACK = 1, ALBUM = 2;
    /** Boost put in the effect while ReplayGain is on; each song's volume then sits below 1. */
    static final float HEADROOM_DB = 12f;
    static final float MIN_DB = -30f, MAX_DB = 12f;

    /** Result for one song, for the volume and the log. */
    static final class Result {
        float db;           // final gain
        float tagDb = Float.NaN, peak = Float.NaN;
        boolean tagged, peakLimited;
    }

    static Result compute(Tags t, int mode, float untaggedDb) {
        Result r = new Result();
        float g = Float.NaN, pk = Float.NaN;
        if (t != null) {
            if (mode == ALBUM) { g = t.albumGain; pk = t.albumPeak; }
            if (Float.isNaN(g)) { g = t.trackGain; pk = t.trackPeak; }
            if (Float.isNaN(g) && mode == TRACK) { g = t.albumGain; pk = t.albumPeak; }
        }
        r.tagged = !Float.isNaN(g);
        r.tagDb = g;
        r.peak = pk;
        float d = r.tagged ? g : untaggedDb;
        if (!Float.isNaN(pk) && pk > 0) {
            float safe = (float) (-20 * Math.log10(pk));
            if (d > safe) { d = safe; r.peakLimited = true; }
        }
        r.db = Math.max(MIN_DB, Math.min(MAX_DB, d));
        return r;
    }

    /** Linear volume (0..1) for a gain when the effect adds headroomDb. */
    static float volume(float db, float headroomDb) {
        return (float) Math.min(1.0, Math.pow(10, (db - headroomDb) / 20.0));
    }
}
