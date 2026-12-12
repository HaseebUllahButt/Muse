package dev.player;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * App settings, shared by all parts of the app. The settings screen edits these keys;
 * each feature reads them. Add new keys here with a one-line comment and a default.
 */
public final class Prefs {
    private Prefs() {}

    public static final String ONYX = "onyx";                        // bool, false

    /** Crossfade between songs in ms; 0 = off. */
    public static final String CROSSFADE_MS = "crossfade_ms";          // int, 0
    /** Gapless playback. */
    public static final String GAPLESS = "gapless";                    // bool, true
    /** Playback speed, 0.5 - 2.0. */
    public static final String SPEED = "speed";                        // float, 1.0
    /** Short volume fade on play and pause. */
    public static final String FADE_ON_PAUSE = "fade_on_pause";        // bool, true
    /** ReplayGain: 0 off, 1 track, 2 album. */
    public static final String REPLAY_GAIN = "replay_gain";            // int, 0
    /** ReplayGain: gain in dB for files without ReplayGain tags (used while ReplayGain is on). */
    public static final String REPLAY_GAIN_PREAMP = "replay_gain_preamp"; // float, 0
    /** Resume playback when headphones connect. */
    public static final String RESUME_ON_HEADSET = "resume_on_headset"; // bool, false
    /** Headset button: double press = next, triple press = previous. */
    public static final String HEADSET_MULTI_PRESS = "headset_multi_press"; // bool, true
    /** Sleep timer fades out over the last 30 s. */
    public static final String SLEEP_FADE = "sleep_fade";              // bool, true
    /** Fetch missing lyrics from the internet (LRCLIB). */
    public static final String LYRICS_ONLINE = "lyrics_online";        // bool, true
    /** Download covers for songs that have none (iTunes, then Deezer). */
    public static final String ART_ONLINE = "art_online";              // bool, true
    /** Show prev/next and rewind/fast-forward buttons around play (spec 1.4 "more buttons"). */
    public static final String EXTRA_BUTTONS = "extra_buttons";        // bool, false
    /** Keep the screen on while the player screen is open. */
    public static final String KEEP_SCREEN_ON = "keep_screen_on";      // bool, false
    /** Show albums as a grid. */
    public static final String ALBUM_GRID = "album_grid";              // bool, true
    /** Hide songs shorter than this many ms from the library. */
    public static final String MIN_SONG_MS = "min_song_ms";            // int, 30000
    /** Music folders chosen by the user (string set of absolute paths). Only songs inside them are shown. Empty = not chosen yet. */
    public static final String MUSIC_FOLDERS = "music_folders";        // Set<String>, empty
    /** Folders hidden from the library (string set of paths). */
    public static final String EXCLUDED_FOLDERS = "excluded_folders";  // Set<String>, empty

    /** The settings store. */
    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static boolean bool(Context c, String key, boolean def) { return get(c).getBoolean(key, def); }
    public static int integer(Context c, String key, int def) { return get(c).getInt(key, def); }
    public static float decimal(Context c, String key, float def) { return get(c).getFloat(key, def); }
}
