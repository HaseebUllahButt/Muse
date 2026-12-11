package dev.player.fx;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A named EQ setting: 10 band gains, preamp, bass and treble (all in dB). */
public final class EqPreset {
    public final String name;
    public final float[] bands;
    public final float preamp, bass, treble;
    public final boolean builtIn;

    public EqPreset(String name, float[] bands, float preamp, float bass, float treble, boolean builtIn) {
        this.name = name;
        this.bands = bands.clone();
        this.preamp = preamp;
        this.bass = bass;
        this.treble = treble;
        this.builtIn = builtIn;
    }

    EqPreset renamed(String n) { return new EqPreset(n, bands, preamp, bass, treble, builtIn); }

    /** True if the given settings match this preset (within 0.05 dB). */
    boolean matches(float[] b, float pre, float bs, float tr) {
        for (int i = 0; i < bands.length; i++) if (Math.abs(bands[i] - b[i]) > 0.05f) return false;
        return Math.abs(preamp - pre) <= 0.05f && Math.abs(bass - bs) <= 0.05f && Math.abs(treble - tr) <= 0.05f;
    }

    private static EqPreset b(String name, float pre, float... g) {
        return new EqPreset(name, g, pre, 0, 0, true);
    }

    /** The built-in presets, in display order. Negative preamp leaves room for boosts. */
    static List<EqPreset> builtIns() {
        List<EqPreset> l = new ArrayList<>();
        //            name               pre    31   62  125  250  500   1k   2k   4k   8k  16k
        l.add(b("Flat",            0,     0,   0,   0,   0,   0,   0,   0,   0,   0,   0));
        // Vocal set: gentle sub and 250 Hz mud cut, broad presence peak at 2-3 kHz, a dip at 5-8 kHz
        // (no harshness), a little air at 16 kHz. Preamp keeps the highest point at -0.5 dB.
        l.add(b("Vocal",          -4.5f, -3,  -2,  -0.5f, -2, -0.5f, 1.5f, 4, 3,  1,   2.5f));
        l.add(b("Vocal warm",     -3.5f, -2,  -0.5f, 1.5f, 0, 1,   1,   3,   2,   0,   1));
        l.add(b("Vocal clarity",  -5,    -6,  -5,  -3,  -2.5f, -0.5f, 2, 4.5f, 3.5f, 1, 2));
        l.add(b("Bass boost",     -4,     6,   5.5f, 4.5f, 2.5f, 1, 0,   0,   0,   0,   0));
        l.add(b("Bass reducer",    0,    -6,  -5,  -4,  -2.5f, -1, 0,  0,   0,   0,   0));
        l.add(b("Treble boost",   -4,     0,   0,   0,   0,   0,   0.5f, 2, 4,  5.5f, 6));
        l.add(b("Rock",           -3,     4.5f, 3.5f, 2, -0.5f, -1.5f, -0.5f, 1.5f, 3, 4, 4.5f));
        l.add(b("Pop",            -2,    -1,   0,   1.5f, 3,  3.5f, 3,  1.5f, 0, -0.5f, -1));
        l.add(b("Jazz",           -2,     3,   2,   1,   1.5f, -1, -1,   0,   1,   2,   3));
        l.add(b("Classical",      -2,     3.5f, 3, 2,   1,   0,   0,   0,   1.5f, 2.5f, 3.5f));
        l.add(b("Electronic",     -4,     5,   4.5f, 1.5f, 0, -1.5f, 1,  0.5f, 1.5f, 4,  5));
        l.add(b("Hip-hop",        -4,     5.5f, 5, 2,   3,  -1,  -1,   1,  -0.5f, 1.5f, 2.5f));
        l.add(b("Acoustic",       -2,     2.5f, 2.5f, 2, 1,   1.5f, 1.5f, 2.5f, 3, 2.5f, 1.5f));
        l.add(b("Loudness",       -5,     6,   4.5f, 2,   0,  -1,  -1.5f, -0.5f, 1.5f, 4, 5));
        l.add(b("Small speakers", -4,    -6,  -4,   1,   3.5f, 2, 0,  1,   2.5f, 3.5f, 2));
        return l;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        JSONArray a = new JSONArray();
        for (float g : bands) a.put((double) g);
        o.put("bands", a);
        o.put("preamp", (double) preamp);
        o.put("bass", (double) bass);
        o.put("treble", (double) treble);
        return o;
    }

    static EqPreset fromJson(JSONObject o) throws JSONException {
        JSONArray a = o.getJSONArray("bands");
        float[] g = new float[Eq.BANDS];
        for (int i = 0; i < g.length && i < a.length(); i++) g[i] = (float) a.getDouble(i);
        return new EqPreset(o.getString("name"), g, (float) o.optDouble("preamp", 0),
                (float) o.optDouble("bass", 0), (float) o.optDouble("treble", 0), false);
    }
}
