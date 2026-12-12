package dev.player.fx;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioRouting;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Virtualizer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * The equalizer: 10 bands, preamp, bass and treble shelves and a limiter, run by DynamicsProcessing
 * on the player's shared audio session. Main thread only.
 *
 * Device profiles: every output (phone speaker, wired headphones, USB audio, each Bluetooth device
 * by name) keeps its own full EQ state, and the right one is switched in when the output changes.
 * With "one profile for all devices" on, a single shared profile is used instead. The screen can
 * edit another device's profile; only the profile in use is heard.
 *
 * How the sound is shaped: the 10 band gains plus the two shelves make one smooth curve (the same
 * curve the screen draws). An optional headphone correction (AutoEq) is added under it as a base
 * layer, and the sum is sampled into 64 narrow (about 1/6 octave) EQ bands, so the correction is
 * followed closely while the user still sees 10 sliders.
 *
 * Also per profile: balance (DynamicsProcessing per-channel input gain) and stereo width. Android's
 * effects work on each channel alone, so a true mid/side width (and narrowing) is not possible here;
 * widening uses the framework Virtualizer, which only works on headphones.
 *
 * ReplayGain adds a fixed boost (headroom) to the input gain; the player lowers each song's volume
 * by its own amount, so loud songs come down and quiet songs can go up, with the limiter on.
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

    /** The full EQ state of one device. */
    private static final class Profile {
        boolean on, limiter = true;
        final float[] bands = new float[BANDS];
        float preamp, bass, treble;
        String preset = "Flat";
        /** Headphone correction (AutoEq): model name, index path and curve; null curve = none. */
        String hpName = "", hpPath = "";
        AutoEq.Curve hp;
        /** -1 = left only .. 0 = centre .. +1 = right only. */
        float balance;
        /** Stereo width in percent, 100 (normal) .. 200 (wide). */
        int width = 100;

        Profile copy() {
            Profile p = new Profile();
            p.on = on; p.limiter = limiter; p.preamp = preamp; p.bass = bass; p.treble = treble; p.preset = preset;
            System.arraycopy(bands, 0, p.bands, 0, BANDS);
            p.hpName = hpName; p.hpPath = hpPath; p.hp = hp; p.balance = balance; p.width = width;
            return p;
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("on", on).put("limiter", limiter).put("preset", preset)
                    .put("preamp", (double) preamp).put("bass", (double) bass).put("treble", (double) treble);
            JSONArray a = new JSONArray();
            for (float g : bands) a.put((double) g);
            o.put("bands", a);
            if (hp != null) {
                JSONArray hz = new JSONArray(), db = new JSONArray();
                for (int i = 0; i < hp.hz.length; i++) { hz.put((double) hp.hz[i]); db.put(Math.round(hp.db[i] * 100) / 100.0); }
                o.put("hp", new JSONObject().put("name", hpName).put("path", hpPath).put("hz", hz).put("db", db));
            }
            o.put("balance", (double) balance).put("width", width);
            return o;
        }

        static Profile fromJson(JSONObject o) {
            Profile p = new Profile();
            p.on = o.optBoolean("on", false);
            p.limiter = o.optBoolean("limiter", true);
            p.preset = o.optString("preset", "");
            p.preamp = clampDb((float) o.optDouble("preamp", 0));
            p.bass = clampDb((float) o.optDouble("bass", 0));
            p.treble = clampDb((float) o.optDouble("treble", 0));
            JSONArray a = o.optJSONArray("bands");
            for (int i = 0; a != null && i < BANDS && i < a.length(); i++) p.bands[i] = clampDb((float) a.optDouble(i, 0));
            JSONObject h = o.optJSONObject("hp");
            JSONArray hz = h == null ? null : h.optJSONArray("hz"), db = h == null ? null : h.optJSONArray("db");
            if (hz != null && db != null && hz.length() == db.length() && hz.length() > 1) {
                float[] f = new float[hz.length()], g = new float[hz.length()];
                for (int i = 0; i < f.length; i++) { f[i] = (float) hz.optDouble(i, 1000); g[i] = (float) db.optDouble(i, 0); }
                p.hp = new AutoEq.Curve(f, g);
                p.hpName = h.optString("name", "");
                p.hpPath = h.optString("path", "");
            }
            p.balance = clampBalance((float) o.optDouble("balance", 0));
            p.width = clampWidth(o.optInt("width", 100));
            return p;
        }
    }

    private static final String TAG = "Eq";
    private static final int FX_BANDS = 64, PUSH_MS = 40, SAVE_MS = 400;
    /** Lowest per-channel gain for balance at the far ends (about silent). */
    private static final float BALANCE_FLOOR_DB = -80f;
    private static final float[] CUTOFF = new float[FX_BANDS], CENTER = new float[FX_BANDS];
    static {
        double lo = 20, ratio = Math.pow(1000, 1.0 / FX_BANDS);   // 20 Hz .. 20 kHz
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
    /** Device key -> profile, in the order devices were first seen. */
    private final LinkedHashMap<String, Profile> profiles = new LinkedHashMap<>();
    private boolean single;
    private String activeKey, editKey;
    // Keep this out of profiles. New devices and shared profiles can copy all the tone settings.
    public static final int MAX_SPEAKER_BOOST = 6;
    private int speakerBoost;
    private AudioRouting player;
    private boolean speaker;
    private final AudioRouting.OnRoutingChangedListener routeChanged = source -> {
        if (player == source) checkOutput();
    };
    private final Runnable checkStarted = this::checkOutput;

    private DynamicsProcessing dp;
    private Virtualizer virt;
    private int session = -1;
    private String error;
    private final float[] sent = new float[FX_BANDS];
    private final float[] sentIn = {Float.NaN, Float.NaN};
    private int sentLimiter = -1, sentEnabled = -1, sentWidth = -1;
    /** ReplayGain boost added to the input gain (set by the player). */
    private float headroom;
    private boolean pushPending, savePending;
    private Toast toast;

    private Eq(Context c) {
        app = c.getApplicationContext();
        prefs = app.getSharedPreferences("eq", Context.MODE_PRIVATE);
        load();
        AudioOutputs out = AudioOutputs.get(app);
        out.addListener(this);
        activeKey = single ? AudioOutputs.ALL : out.key();
        profile(activeKey);
        editKey = activeKey;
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
        Profile p = active();
        try {
            DynamicsProcessing.Config.Builder b = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    true, FX_BANDS, false, 0, false, 0, true);
            DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, FX_BANDS);
            for (int k = 0; k < FX_BANDS; k++) {
                sent[k] = fxGain(p, k);
                eq.setBand(k, new DynamicsProcessing.EqBand(true, CUTOFF[k], sent[k]));
            }
            b.setPreEqAllChannelsTo(eq);
            sentLimiter = limiterMode(p);
            b.setLimiterAllChannelsTo(limiterFx(sentLimiter));
            for (int ch = 0; ch < 2; ch++) {
                sentIn[ch] = inputGain(p, ch);
                b.setInputGainByChannelIndex(ch, sentIn[ch]);
            }
            dp = new DynamicsProcessing(0, session, b.build());
            dp.setEnabled(running(p));
            sentEnabled = running(p) ? 1 : 0;
            error = null;
            Log.i(TAG, "attached to session " + session + ": " + debugState());
        } catch (Throwable t) {
            Log.w(TAG, "DynamicsProcessing not available", t);
            error = "This phone does not allow the equalizer";
            releaseFx();
        }
        try {
            virt = new Virtualizer(0, session);
            sentWidth = -1;
            applyWidth(p);
        } catch (Throwable t) {
            Log.w(TAG, "Virtualizer not available", t);
            virt = null;
        }
    }

    private void releaseFx() {
        if (dp != null) {
            try { dp.release(); } catch (Throwable ignored) { }
        }
        dp = null;
        if (virt != null) {
            try { virt.release(); } catch (Throwable ignored) { }
        }
        virt = null;
    }

    /** Follow the track that plays now. A connected device list alone cannot confirm the route. */
    public void followOutput(AudioRouting source) {
        if (source != player) {
            if (speakerBoost > 0) watchRoute(false);
            player = source;
            if (speakerBoost > 0) watchRoute(true);
        }
        if (speakerBoost > 0) checkOutput();
    }

    private void watchRoute(boolean watch) {
        h.removeCallbacks(checkStarted);
        if (player == null) return;
        try {
            if (watch) {
                player.addOnRoutingChangedListener(routeChanged, h);
                // Some players do not report a route until the first buffer reaches the output.
                h.postDelayed(checkStarted, 150);
            } else player.removeOnRoutingChangedListener(routeChanged);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot monitor audio output", e);
            player = null;
        }
    }

    private void checkOutput() {
        AudioDeviceInfo device = null;
        if (speakerBoost > 0 && player != null) {
            try { device = player.getRoutedDevice(); }
            catch (RuntimeException ignored) { } // A released or unknown route gets no boost.
        }
        boolean builtIn = device != null && device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
        if (speaker == builtIn) return;
        speaker = builtIn;
        h.removeCallbacks(push);
        push.run();
    }

    public int speakerBoost() { return speakerBoost; }
    public void setSpeakerBoost(int db) {
        db = Math.max(0, Math.min(MAX_SPEAKER_BOOST, db));
        if (db == speakerBoost) return;
        boolean toggle = db == 0 || speakerBoost == 0;
        speakerBoost = db;
        if (toggle) {
            watchRoute(db > 0);
            checkOutput();
        }
        schedulePush();
        scheduleSave();
        fire();
    }

    private int activeBoost() {
        return speaker && AudioOutputs.SPEAKER.equals(AudioOutputs.get(app).key()) ? speakerBoost : 0;
    }

    private boolean running(Profile p) { return p.on || headroom != 0 || p.balance != 0 || activeBoost() > 0; }

    /** 0 = off, 1 = normal limiter, 2 and up = limiter with speaker gain. */
    private int limiterMode(Profile p) {
        int boost = activeBoost();
        return boost > 0 || (p.on && p.limiter) || headroom > 0 ? 1 + boost : 0;
    }

    /** Preamp (when the EQ is on) + ReplayGain boost + balance, for channel 0 (left) or 1 (right). */
    private float inputGain(Profile p, int ch) {
        float g = (p.on ? p.preamp : 0) + headroom;
        float side = ch == 0 ? 1 - Math.max(0, p.balance) : 1 + Math.min(0, p.balance);
        if (side < 1) g += Math.max(BALANCE_FLOOR_DB, (float) (20 * Math.log10(Math.max(1e-5, side))));
        return Math.round(g * 100f) / 100f;
    }

    /** Width 100% = Virtualizer off; 200% = full strength. Only heard on headphones. */
    private void applyWidth(Profile p) {
        if (virt == null || p.width == sentWidth) return;
        try {
            boolean wide = p.width > 100;
            if (wide && virt.getStrengthSupported()) virt.setStrength((short) Math.round((p.width - 100) * 10));
            virt.setEnabled(wide);
            sentWidth = p.width;
        } catch (RuntimeException e) {
            Log.w(TAG, "width " + p.width, e);
        }
    }

    private static DynamicsProcessing.Limiter limiterFx(int mode) {
        if (mode > 1) {
            // Lower the threshold by the same amount as the gain after limiting.
            // Both channels share one gain envelope. Allow 3 dB for the difference
            // between a sine wave's average power and peak, plus 1.5 dB of headroom.
            float db = mode - 1;
            return new DynamicsProcessing.Limiter(true, true, 0, 1f, 100f, 40f, -4.5f - db, db);
        }
        return new DynamicsProcessing.Limiter(true, mode == 1, 0, 1f, 60f, 10f, -1f, 0f);
    }

    /** True if the effect is running on the player. */
    public boolean isAttached() { return dp != null; }

    // ---- ReplayGain (set by the player) ----

    /** Fixed boost in dB added before the EQ while ReplayGain is on (0 = off). */
    public void setHeadroom(float db) {
        if (db == headroom) return;
        headroom = db;
        forcePush();
        Log.i(TAG, "ReplayGain headroom " + db + " dB: " + debugState());
    }

    /** The boost really applied: 0 if the effect is not running on this phone. */
    public float headroom() { return dp != null ? headroom : 0; }

    /** A message when the equalizer cannot work on this phone, else null. */
    public String error() { return error; }

    // ---- Device profiles ----

    private Profile profile(String key) {
        Profile p = profiles.get(key);
        if (p == null) {
            // A new device starts as a copy of what is heard now, so the sound does not jump.
            Profile from = activeKey == null ? null : profiles.get(activeKey);
            p = from != null ? from.copy() : new Profile();
            profiles.put(key, p);
            scheduleSave();
        }
        return p;
    }

    private Profile active() { return profile(activeKey); }
    private Profile edit() { return profile(editKey); }

    /** Key of the profile being heard ("all" when one profile is used for every device). */
    public String activeProfile() { return activeKey; }

    /** Key of the profile the screen is editing. */
    public String editingProfile() { return editKey; }

    /** True if edits are heard right now. */
    public boolean isEditingActive() { return editKey.equals(activeKey); }

    /** Known device keys, the one in use first. Empty list items never appear. */
    public List<String> knownDevices() {
        ArrayList<String> l = new ArrayList<>();
        for (String k : profiles.keySet()) if (!AudioOutputs.ALL.equals(k)) l.add(k);
        if (!l.contains(AudioOutputs.SPEAKER)) l.add(0, AudioOutputs.SPEAKER);
        String now = AudioOutputs.get(app).key();
        if (l.remove(now)) l.add(0, now);
        return l;
    }

    /** "Vocal", "Rock (edited)", "Custom" or "Off" for a device's profile. */
    public String profileSummary(String key) {
        Profile p = profiles.get(key);
        if (p == null) return "Not set up yet";
        String s = p.on ? presetLabelOf(p) : "Off";
        if (p.on && p.hp != null) s += " · " + p.hpName;
        return s;
    }

    /** Edits another device's profile (it is heard when that device plays). */
    public void editProfile(String key) {
        if (key == null || key.equals(editKey)) return;
        profile(key);
        editKey = key;
        fire();
    }

    /** Copies a whole profile from one device to another. */
    public void copyProfile(String from, String to) {
        if (from == null || to == null || from.equals(to)) return;
        profiles.put(to, profile(from).copy());
        if (to.equals(activeKey)) forcePush();
        changed();
    }

    /** Forgets a device's profile (not the speaker or the one in use). */
    public void forgetProfile(String key) {
        if (key == null || key.equals(activeKey) || AudioOutputs.SPEAKER.equals(key)) return;
        profiles.remove(key);
        if (key.equals(editKey)) editKey = activeKey;
        changed();
    }

    /** "One profile for all devices". */
    public boolean isSingleProfile() { return single; }

    public void setSingleProfile(boolean on) {
        if (on == single) return;
        String from = activeKey;
        single = on;
        if (on && !profiles.containsKey(AudioOutputs.ALL)) profiles.put(AudioOutputs.ALL, profile(from).copy());
        switchTo(on ? AudioOutputs.ALL : AudioOutputs.get(app).key(), false);
    }

    @Override public void onOutputChanged(String oldKey, String newKey) {
        Log.i(TAG, "output " + oldKey + " -> " + newKey);
        if (speakerBoost > 0) checkOutput();
        if (single) { forcePush(); fire(); return; }
        switchTo(newKey, true);
    }

    private void switchTo(String key, boolean announce) {
        boolean editingActive = isEditingActive();
        activeKey = key;
        Profile p = profile(key);
        if (editingActive || !profiles.containsKey(editKey)) editKey = key;
        forcePush();
        changed();
        Log.i(TAG, "profile " + key + ": " + (p.on ? p.preset : "off"));
        if (announce) {
            String what = p.on ? (presetLabelOf(p)) : "off";
            if (toast != null) toast.cancel();
            toast = Toast.makeText(app, "EQ for " + AudioOutputs.label(key) + ": " + what, Toast.LENGTH_SHORT);
            toast.show();
        }
    }

    // ---- Settings (of the profile being edited) ----

    public boolean isEnabled() { return edit().on; }
    public void setEnabled(boolean on) { Profile p = edit(); if (on != p.on) { p.on = on; changed(); } }

    public boolean isLimiter() { return edit().limiter; }
    public void setLimiter(boolean on) { Profile p = edit(); if (on != p.limiter) { p.limiter = on; changed(); } }

    public float band(int i) { return edit().bands[i]; }
    public float[] bands() { return edit().bands.clone(); }
    public void setBand(int i, float db) {
        Profile p = edit();
        db = clampDb(db);
        if (db == p.bands[i]) return;
        p.bands[i] = db;
        changed();
    }

    public float preamp() { return edit().preamp; }
    public void setPreamp(float db) { Profile p = edit(); db = clampDb(db); if (db != p.preamp) { p.preamp = db; changed(); } }

    public float bass() { return edit().bass; }
    public void setBass(float db) { Profile p = edit(); db = clampDb(db); if (db != p.bass) { p.bass = db; changed(); } }

    public float treble() { return edit().treble; }
    public void setTreble(float db) { Profile p = edit(); db = clampDb(db); if (db != p.treble) { p.treble = db; changed(); } }

    // ---- Headphone correction (of the profile being edited) ----

    /** The chosen headphone model, or "" for none. */
    public String headphone() { Profile p = edit(); return p.hp == null ? "" : p.hpName; }

    /** Index path of the chosen model ("" for none). */
    String headphonePath() { Profile p = edit(); return p.hp == null ? "" : p.hpPath; }

    /** Puts a headphone correction under the user's bands (null curve = remove it). */
    void setHeadphone(String name, String path, AutoEq.Curve c) {
        Profile p = edit();
        p.hp = c;
        p.hpName = c == null ? "" : name;
        p.hpPath = c == null ? "" : path;
        changed();
        Log.i(TAG, "headphone for " + editKey + ": " + (c == null ? "none" : name));
    }

    /** The correction in dB at a frequency (0 if none), for drawing. */
    public float headphoneGain(float hz) { Profile p = edit(); return p.hp == null ? 0 : p.hp.at(hz); }

    // ---- Balance and width (of the profile being edited) ----

    public float balance() { return edit().balance; }
    public void setBalance(float b) { Profile p = edit(); b = clampBalance(b); if (b != p.balance) { p.balance = b; changed(); } }

    public int width() { return edit().width; }
    public void setWidth(int w) { Profile p = edit(); w = clampWidth(w); if (w != p.width) { p.width = w; changed(); } }

    /** True if the phone can make the sound wider (Virtualizer present). */
    public boolean widthAvailable() { return virt != null; }

    private static float clampBalance(float b) {
        if (Float.isNaN(b)) return 0;
        return Math.max(-1f, Math.min(1f, Math.round(b * 100f) / 100f));
    }

    private static int clampWidth(int w) { return Math.max(100, Math.min(200, w)); }

    /** Sets every value at once (used by animations). */
    public void setAll(float[] b, float pre, float bs, float tr) {
        Profile p = edit();
        for (int i = 0; i < BANDS; i++) p.bands[i] = clampDb(b[i]);
        p.preamp = clampDb(pre);
        p.bass = clampDb(bs);
        p.treble = clampDb(tr);
        changed();
    }

    private static float clampDb(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(-MAX_DB, Math.min(MAX_DB, Math.round(v * 10f) / 10f));
    }

    // ---- Curve ----

    /** The total boost or cut in dB at a frequency (bands plus shelves, without preamp). */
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

    private static float fxGain(Profile p, int k) {
        if (!p.on) return 0;
        float g = response(p.bands, p.bass, p.treble, CENTER[k]);
        if (p.hp != null) g += p.hp.at(CENTER[k]);
        g = Math.max(-30f, Math.min(24f, g));
        return Math.round(g * 100f) / 100f;
    }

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
    public String presetName() { return edit().preset; }

    /** True if the values no longer match the chosen preset. */
    public boolean isModified() { return modified(edit()); }

    private boolean modified(Profile p) {
        EqPreset pr = find(p.preset);
        return pr == null || !pr.matches(p.bands, p.preamp, p.bass, p.treble);
    }

    /** "Rock", "Rock (edited)" or "Custom". */
    public String presetLabel() { return presetLabelOf(edit()); }

    private String presetLabelOf(Profile p) {
        EqPreset pr = find(p.preset);
        if (pr == null) return "Custom";
        return modified(p) ? pr.name + " (edited)" : pr.name;
    }

    /** Loads a preset's values. */
    public void apply(EqPreset pr) {
        if (pr == null) return;
        Profile p = edit();
        p.preset = pr.name;
        System.arraycopy(pr.bands, 0, p.bands, 0, BANDS);
        p.preamp = pr.preamp;
        p.bass = pr.bass;
        p.treble = pr.treble;
        changed();
    }

    /** Back to flat, with tone and preamp at 0. */
    public void reset() { apply(builtIns.get(0)); }

    /** Why a name cannot be used for a preset, or null if it is fine. */
    public String checkName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) return "Type a name";
        if (n.length() > 40) return "That name is too long";
        for (EqPreset p : builtIns) if (p.name.equalsIgnoreCase(n)) return "A built-in preset has that name";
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
        Profile cur = edit();
        EqPreset p = new EqPreset(n, cur.bands, cur.preamp, cur.bass, cur.treble, false);
        boolean replaced = false;
        for (int i = 0; i < user.size(); i++) {
            if (user.get(i).name.equalsIgnoreCase(n)) { user.set(i, p); replaced = true; break; }
        }
        if (!replaced) user.add(p);
        cur.preset = n;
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
        for (Profile pr : profiles.values()) if (p.name.equalsIgnoreCase(pr.preset)) pr.preset = n;
        changed();
    }

    public void delete(EqPreset p) {
        if (p.builtIn || !user.remove(p)) return;
        for (Profile pr : profiles.values()) if (p.name.equalsIgnoreCase(pr.preset)) pr.preset = "";
        changed();
    }

    // ---- Effect updates and saving ----

    private void schedulePush() {
        if (!pushPending) { pushPending = true; h.postDelayed(push, PUSH_MS); }
    }

    private void changed() {
        if (isEditingActive()) schedulePush();
        if (isEditingActive()) { h.removeCallbacks(logState); h.postDelayed(logState, 800); }
        scheduleSave();
        fire();
    }

    private void scheduleSave() {
        if (!savePending) { savePending = true; h.postDelayed(save, SAVE_MS); }
    }

    private void forcePush() {
        for (int k = 0; k < FX_BANDS; k++) sent[k] = Float.NaN;
        sentIn[0] = sentIn[1] = Float.NaN;
        sentLimiter = -1;
        sentEnabled = -1;
        sentWidth = -1;
        h.removeCallbacks(push);
        pushPending = false;
        push.run();
    }

    private void fire() { for (Listener l : new ArrayList<>(listeners)) l.onEqChanged(); }

    private final Runnable push = () -> {
        pushPending = false;
        Profile p = active();
        applyWidth(p);
        if (dp == null) return;
        try {
            for (int k = 0; k < FX_BANDS; k++) {
                float g = fxGain(p, k);
                if (!Float.isNaN(sent[k]) && Math.abs(g - sent[k]) < 0.05f) continue;
                dp.setPreEqBandAllChannelsTo(k, new DynamicsProcessing.EqBand(true, CUTOFF[k], g));
                sent[k] = g;
            }
            for (int ch = 0; ch < 2; ch++) {
                float g = inputGain(p, ch);
                if (g != sentIn[ch]) { dp.setInputGainbyChannel(ch, g); sentIn[ch] = g; }
            }
            int lim = limiterMode(p), run = running(p) ? 1 : 0;
            if (lim != sentLimiter) { dp.setLimiterAllChannelsTo(limiterFx(lim)); sentLimiter = lim; }
            if (run != sentEnabled) { dp.setEnabled(run == 1); sentEnabled = run; }
        } catch (RuntimeException e) {
            Log.w(TAG, "effect lost, making it again", e);
            create();
        }
    };

    private final Runnable save = this::saveNow;
    /** One log line with what the effect really holds, a moment after the last change. */
    private final Runnable logState = () -> Log.i(TAG, "now: " + debugState());

    private void saveNow() {
        savePending = false;
        JSONArray u = new JSONArray();
        JSONObject pr = new JSONObject();
        try {
            for (EqPreset p : user) u.put(p.toJson());
            for (java.util.Map.Entry<String, Profile> e : profiles.entrySet()) pr.put(e.getKey(), e.getValue().toJson());
        } catch (JSONException e) { Log.w(TAG, "save", e); }
        prefs.edit()
                .putInt("speakerBoost", speakerBoost)
                .putBoolean("single", single)
                .putString("profiles", pr.toString())
                .putString("user", u.toString())
                .apply();
    }

    private void load() {
        speakerBoost = Math.max(0, Math.min(MAX_SPEAKER_BOOST, prefs.getInt("speakerBoost", 0)));
        single = prefs.getBoolean("single", false);
        try {
            JSONObject pr = new JSONObject(prefs.getString("profiles", "{}"));
            for (Iterator<String> it = pr.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = pr.optJSONObject(k);
                if (o != null) profiles.put(k, Profile.fromJson(o));
            }
        } catch (JSONException e) { Log.w(TAG, "bad profiles", e); }
        try {
            JSONArray u = new JSONArray(prefs.getString("user", "[]"));
            for (int i = 0; i < u.length(); i++) user.add(EqPreset.fromJson(u.getJSONObject(i)));
        } catch (JSONException e) { Log.w(TAG, "bad user presets", e); }
    }

    /** One line about the effect, for logs and tests. */
    public String debugState() {
        if (dp == null) return "no effect" + (error != null ? " (" + error + ")" : "");
        StringBuilder b = new StringBuilder();
        try {
            b.append("session=").append(session)
                    .append(" profile=").append(activeKey)
                    .append(" enabled=").append(dp.getEnabled())
                    .append(" control=").append(dp.hasControl())
                    .append(" eqOn=").append(active().on)
                    .append(" headphone=").append(active().hp == null ? "none" : active().hpName)
                    .append(String.format(Locale.US, " inGain L=%.2f R=%.2f", dp.getInputGainByChannelIndex(0),
                            dp.getInputGainByChannelIndex(1)))
                    .append(" headroom=").append(headroom)
                    .append(" limiter=").append(dp.getLimiterByChannelIndex(0).isEnabled())
                    .append(" width=").append(active().width);
            if (virt != null) b.append(" virt=").append(virt.getEnabled()).append("/").append(virt.getRoundedStrength());
            b.append(" eq[");
            for (int k = 0; k < FX_BANDS; k += 6) {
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
