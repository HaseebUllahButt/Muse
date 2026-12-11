package dev.player.fx;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.audiofx.DynamicsProcessing;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * The equalizer: 10 bands, preamp, bass and treble shelves and a limiter, run by DynamicsProcessing
 * on the player's shared audio session. Holds presets (built-in and the user's own), the optional
 * preset per output, and saves everything. Main thread only.
 *
 * How the sound is shaped: the 10 band gains plus the two shelves make one smooth curve (the same
 * curve the screen draws). That curve is sampled into 32 narrow EQ bands of the effect.
 */
public final class Eq implements AudioOutputs.Listener {
    public static final int BANDS = 10;
    /** Band centres in Hz (exact octaves; shown rounded as 31, 62, ... 16k). */
    public static final float[] FREQS = {31.25f, 62.5f, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    public static final String[] LABELS = {"31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"};
    public static final float MAX_DB = 15f;
    /** Shelf corner frequencies for the bass and treble knobs. */
    public static final float BASS_HZ = 120f, TREBLE_HZ = 6000f;

    public interface Listener { void onEqChanged(); }

    private static final String TAG = "Eq";
    private static final int FX_BANDS = 32, PUSH_MS = 40, SAVE_MS = 400;
    private static final float[] CUTOFF = new float[FX_BANDS], CENTER = new float[FX_BANDS];
    static {
        double lo = 20, ratio = Math.pow(1000, 1.0 / FX_BANDS);   // 20 Hz .. 20 kHz, ~1/3 octave each
        for (int k = 0; k < FX_BANDS; k++) {
            double a = lo * Math.pow(ratio, k), b = lo * Math.pow(ratio, k + 1);
            CUTOFF[k] = (float) b;
            CENTER[k] = (float) Math.sqrt(a * b);
        }
    }

    private static Eq instance;

    private final Context app;
    private final SharedPreferences prefs;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final List<EqPreset> builtIns = EqPreset.builtIns();
    private final ArrayList<EqPreset> user = new ArrayList<>();
    private JSONObject auto = new JSONObject();

    private boolean enabled, limiter;
    private final float[] bands = new float[BANDS];
    private float preamp, bass, treble;
    private String presetName;

    private DynamicsProcessing dp;
    private int session = -1;
    private String error;
    private final float[] sent = new float[FX_BANDS];
    private float sentPreamp = Float.NaN;
    private int sentLimiter = -1, sentEnabled = -1;
    private boolean pushPending, savePending;

    private Eq(Context c) {
        app = c.getApplicationContext();
        prefs = app.getSharedPreferences("eq", Context.MODE_PRIVATE);
        load();
        AudioOutputs.get(app).addListener(this);
    }

    public static Eq get(Context c) {
        if (instance == null) instance = new Eq(c);
        return instance;
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    // ---- Attaching to the player ----

    /** Puts the effect on the player's audio session (called by Player). Safe to call again. */
    public void attach(int sessionId) {
        if (sessionId == session && dp != null) return;
        session = sessionId;
        create();
    }

    private void create() {
        releaseFx();
        if (session <= 0) return;
        try {
            DynamicsProcessing.Config.Builder b = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    true, FX_BANDS, false, 0, false, 0, true);
            DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, FX_BANDS);
            for (int k = 0; k < FX_BANDS; k++) {
                sent[k] = fxGain(k);
                eq.setBand(k, new DynamicsProcessing.EqBand(true, CUTOFF[k], sent[k]));
            }
            b.setPreEqAllChannelsTo(eq);
            b.setLimiterAllChannelsTo(limiterFx());
            b.setInputGainAllChannelsTo(preamp);
            dp = new DynamicsProcessing(0, session, b.build());
            sentPreamp = preamp;
            sentLimiter = limiter ? 1 : 0;
            dp.setEnabled(enabled);
            sentEnabled = enabled ? 1 : 0;
            error = null;
            Log.i(TAG, "attached to session " + session + ": " + debugState());
        } catch (Throwable t) {
            Log.w(TAG, "DynamicsProcessing not available", t);
            error = "This phone does not allow the equalizer";
            releaseFx();
        }
    }

    private void releaseFx() {
        if (dp != null) {
            try { dp.release(); } catch (Throwable ignored) { }
        }
        dp = null;
    }

    private DynamicsProcessing.Limiter limiterFx() {
        // in use, on/off, link group 0, attack 1 ms, release 60 ms, ratio 10:1, threshold -1 dB, no post gain
        return new DynamicsProcessing.Limiter(true, limiter, 0, 1f, 60f, 10f, -1f, 0f);
    }

    /** True if the effect is running on the player. */
    public boolean isAttached() { return dp != null; }

    /** A message when the equalizer cannot work on this phone, else null. */
    public String error() { return error; }

    // ---- Settings ----

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean on) { if (on != enabled) { enabled = on; changed(); } }

    public boolean isLimiter() { return limiter; }
    public void setLimiter(boolean on) { if (on != limiter) { limiter = on; changed(); } }

    public float band(int i) { return bands[i]; }
    public float[] bands() { return bands.clone(); }
    public void setBand(int i, float db) {
        db = clampDb(db);
        if (db == bands[i]) return;
        bands[i] = db;
        changed();
    }

    public float preamp() { return preamp; }
    public void setPreamp(float db) { db = clampDb(db); if (db != preamp) { preamp = db; changed(); } }

    public float bass() { return bass; }
    public void setBass(float db) { db = clampDb(db); if (db != bass) { bass = db; changed(); } }

    public float treble() { return treble; }
    public void setTreble(float db) { db = clampDb(db); if (db != treble) { treble = db; changed(); } }

    /** Sets every value at once (used by animations). */
    public void setAll(float[] b, float pre, float bs, float tr) {
        for (int i = 0; i < BANDS; i++) bands[i] = clampDb(b[i]);
        preamp = clampDb(pre);
        bass = clampDb(bs);
        treble = clampDb(tr);
        changed();
    }

    private static float clampDb(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(-MAX_DB, Math.min(MAX_DB, Math.round(v * 10f) / 10f));
    }

    // ---- Curve ----

    /** The total boost or cut in dB at a frequency (bands plus shelves, without preamp). */
    public float response(float hz) { return response(bands, bass, treble, hz); }

    /** Same as response(hz) for any set of values (the screen uses it while animating). */
    public static float response(float[] b, float bass, float treble, float hz) {
        float x = (float) (Math.log(hz / FREQS[0]) / Math.log(2));   // 0 at 31 Hz .. 9 at 16 kHz
        float r = interp(b, x);
        float lo = hz / BASS_HZ, hi = TREBLE_HZ / hz;
        r += bass / (1 + lo * lo);
        r += treble / (1 + hi * hi);
        return Math.max(-24f, Math.min(24f, r));
    }

    /** Smooth curve through the band points that never overshoots them (monotone cubic). */
    static float interp(float[] y, float x) {
        int n = y.length;
        if (x <= 0) return y[0];
        if (x >= n - 1) return y[n - 1];
        int i = (int) x;
        float t = x - i;
        float m0 = slope(y, i), m1 = slope(y, i + 1);
        float t2 = t * t, t3 = t2 * t;
        return (2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * m0 + (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * m1;
    }

    private static float slope(float[] y, int i) {
        if (i <= 0 || i >= y.length - 1) return 0;
        float d0 = y[i] - y[i - 1], d1 = y[i + 1] - y[i];
        if (d0 * d1 <= 0) return 0;
        return 2 * d0 * d1 / (d0 + d1);
    }

    private float fxGain(int k) { return Math.round(response(CENTER[k]) * 100f) / 100f; }

    // ---- Presets ----

    /** Built-in presets first, then the user's own. */
    public List<EqPreset> presets() {
        ArrayList<EqPreset> l = new ArrayList<>(builtIns);
        l.addAll(user);
        return Collections.unmodifiableList(l);
    }

    public EqPreset find(String name) {
        if (name == null) return null;
        for (EqPreset p : builtIns) if (p.name.equalsIgnoreCase(name)) return p;
        for (EqPreset p : user) if (p.name.equalsIgnoreCase(name)) return p;
        return null;
    }

    /** Name of the last chosen preset ("" if none). See isModified(). */
    public String presetName() { return presetName; }

    /** True if the values no longer match the chosen preset. */
    public boolean isModified() {
        EqPreset p = find(presetName);
        return p == null || !p.matches(bands, preamp, bass, treble);
    }

    /** "Rock", "Rock (edited)" or "Custom". */
    public String presetLabel() {
        EqPreset p = find(presetName);
        if (p == null) return "Custom";
        return isModified() ? p.name + " (edited)" : p.name;
    }

    /** Loads a preset's values. */
    public void apply(EqPreset p) {
        if (p == null) return;
        presetName = p.name;
        System.arraycopy(p.bands, 0, bands, 0, BANDS);
        preamp = p.preamp;
        bass = p.bass;
        treble = p.treble;
        changed();
    }

    /** Marks a preset as chosen without changing values (after an animated apply). */
    public void setPresetName(String name) { presetName = name == null ? "" : name; changed(); }

    /** Back to flat, with tone and preamp at 0. */
    public void reset() { apply(builtIns.get(0)); }

    /** Why a name cannot be used for a new or renamed preset, or null if fine. */
    public String checkName(String name, String renaming) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) return "Type a name";
        if (n.length() > 40) return "That name is too long";
        for (EqPreset p : builtIns) if (p.name.equalsIgnoreCase(n)) return "A built-in preset has that name";
        if (renaming != null && renaming.equalsIgnoreCase(n)) return null;
        return null;
    }

    /** True if a user preset with this name exists (saving would replace it). */
    public boolean userExists(String name) {
        for (EqPreset p : user) if (p.name.equalsIgnoreCase(name.trim())) return true;
        return false;
    }

    /** Saves the current values as a user preset (replaces one with the same name). */
    public EqPreset saveAs(String name) {
        String n = name.trim();
        EqPreset p = new EqPreset(n, bands, preamp, bass, treble, false);
        boolean replaced = false;
        for (int i = 0; i < user.size(); i++) {
            if (user.get(i).name.equalsIgnoreCase(n)) { user.set(i, p); replaced = true; break; }
        }
        if (!replaced) user.add(p);
        presetName = n;
        changed();
        return p;
    }

    public void rename(EqPreset p, String newName) {
        String n = newName.trim();
        int i = user.indexOf(p);
        if (i < 0 || p.builtIn) return;
        for (int j = user.size() - 1; j >= 0; j--) {
            if (j != i && user.get(j).name.equalsIgnoreCase(n)) { user.remove(j); if (j < i) i--; }
        }
        user.set(i, p.renamed(n));
        if (p.name.equalsIgnoreCase(presetName)) presetName = n;
        renameAuto(p.name, n);
        changed();
    }

    public void delete(EqPreset p) {
        if (p.builtIn || !user.remove(p)) return;
        if (p.name.equalsIgnoreCase(presetName)) presetName = "";
        renameAuto(p.name, null);
        changed();
    }

    // ---- Preset per output ----

    /** Current output key, see AudioOutputs. */
    public String output() { return AudioOutputs.get(app).key(); }

    /** The preset name used automatically for an output, or null. */
    public String autoPreset(String outputKey) {
        String n = auto.optString(outputKey, "");
        return n.isEmpty() || find(n) == null ? null : n;
    }

    /** Sets (or clears with null) the automatic preset for an output. */
    public void setAutoPreset(String outputKey, String presetName) {
        try {
            if (presetName == null) auto.remove(outputKey); else auto.put(outputKey, presetName);
        } catch (JSONException ignored) { }
        changed();
    }

    private void renameAuto(String from, String to) {
        ArrayList<String> keys = new ArrayList<>();
        for (Iterator<String> it = auto.keys(); it.hasNext(); ) keys.add(it.next());
        for (String k : keys) {
            if (!from.equalsIgnoreCase(auto.optString(k))) continue;
            try { if (to == null) auto.remove(k); else auto.put(k, to); } catch (JSONException ignored) { }
        }
    }

    @Override public void onOutputChanged(String oldKey, String newKey) {
        String n = autoPreset(newKey);
        Log.i(TAG, "output " + oldKey + " -> " + newKey + (n != null ? ", preset " + n : ""));
        if (n != null) apply(find(n)); else fire();
    }

    // ---- Effect updates and saving ----

    private void changed() {
        if (!pushPending) { pushPending = true; h.postDelayed(push, PUSH_MS); }
        if (!savePending) { savePending = true; h.postDelayed(save, SAVE_MS); }
        fire();
    }

    private void fire() { for (Listener l : new ArrayList<>(listeners)) l.onEqChanged(); }

    private final Runnable push = () -> {
        pushPending = false;
        if (dp == null) return;
        try {
            for (int k = 0; k < FX_BANDS; k++) {
                float g = fxGain(k);
                if (Math.abs(g - sent[k]) < 0.05f) continue;
                dp.setPreEqBandAllChannelsTo(k, new DynamicsProcessing.EqBand(true, CUTOFF[k], g));
                sent[k] = g;
            }
            if (preamp != sentPreamp) { dp.setInputGainAllChannelsTo(preamp); sentPreamp = preamp; }
            if ((limiter ? 1 : 0) != sentLimiter) { dp.setLimiterAllChannelsTo(limiterFx()); sentLimiter = limiter ? 1 : 0; }
            if ((enabled ? 1 : 0) != sentEnabled) { dp.setEnabled(enabled); sentEnabled = enabled ? 1 : 0; }
        } catch (RuntimeException e) {
            Log.w(TAG, "effect lost, making it again", e);
            create();
        }
    };

    private final Runnable save = this::saveNow;

    private void saveNow() {
        savePending = false;
        JSONArray u = new JSONArray();
        try { for (EqPreset p : user) u.put(p.toJson()); } catch (JSONException ignored) { }
        prefs.edit()
                .putBoolean("on", enabled)
                .putBoolean("limiter", limiter)
                .putString("bands", csv(bands))
                .putFloat("preamp", preamp)
                .putFloat("bass", bass)
                .putFloat("treble", treble)
                .putString("preset", presetName)
                .putString("user", u.toString())
                .putString("auto", auto.toString())
                .apply();
    }

    private void load() {
        enabled = prefs.getBoolean("on", false);
        limiter = prefs.getBoolean("limiter", true);
        String[] parts = prefs.getString("bands", "").split(",");
        for (int i = 0; i < BANDS; i++) {
            try { bands[i] = i < parts.length ? clampDb(Float.parseFloat(parts[i])) : 0; }
            catch (NumberFormatException e) { bands[i] = 0; }
        }
        preamp = clampDb(prefs.getFloat("preamp", 0));
        bass = clampDb(prefs.getFloat("bass", 0));
        treble = clampDb(prefs.getFloat("treble", 0));
        presetName = prefs.getString("preset", "Flat");
        try {
            JSONArray u = new JSONArray(prefs.getString("user", "[]"));
            for (int i = 0; i < u.length(); i++) user.add(EqPreset.fromJson(u.getJSONObject(i)));
        } catch (JSONException e) { Log.w(TAG, "bad user presets", e); }
        try { auto = new JSONObject(prefs.getString("auto", "{}")); }
        catch (JSONException e) { auto = new JSONObject(); }
    }

    private static String csv(float[] a) {
        StringBuilder b = new StringBuilder();
        for (float v : a) { if (b.length() > 0) b.append(','); b.append(v); }
        return b.toString();
    }

    /** One line about the effect, for logs and tests. */
    public String debugState() {
        if (dp == null) return "no effect" + (error != null ? " (" + error + ")" : "");
        StringBuilder b = new StringBuilder();
        try {
            b.append("session=").append(session)
                    .append(" enabled=").append(dp.getEnabled())
                    .append(" control=").append(dp.hasControl())
                    .append(" preamp=").append(dp.getInputGainByChannelIndex(0))
                    .append(" limiter=").append(dp.getLimiterByChannelIndex(0).isEnabled())
                    .append(" eq[");
            for (int k = 0; k < FX_BANDS; k += 4) {
                DynamicsProcessing.EqBand e = dp.getPreEqBandByChannelIndex(0, k);
                b.append(String.format(Locale.US, "%s%.0fHz=%.1f", k == 0 ? "" : " ", e.getCutoffFrequency(), e.getGain()));
            }
            b.append("]");
        } catch (RuntimeException e) {
            b.append(" error ").append(e);
        }
        return b.toString();
    }
}
