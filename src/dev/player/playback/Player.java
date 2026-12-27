package dev.player.playback;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import dev.player.Prefs;
import dev.player.huddle.Huddle;
import dev.player.huddle.core.Diag;
import dev.player.fx.AudioOutputs;
import dev.player.fx.Eq;
import dev.player.fx.SleepTimer;
import dev.player.library.Stats;
import dev.player.tags.TagReader;
import dev.player.tags.Tags;

import dev.player.library.Album;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.Song;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The one place the UI talks to for playback. Call everything on the main thread.
 * Listener callbacks also arrive on the main thread.
 */
public final class Player implements Engine.Callback {
    public static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;
    /** Where the current list came from; decides what nextCategory() jumps over. */
    public static final int CATEGORY_ALBUM = 0, CATEGORY_FOLDER = 1;

    /** Playback events. All methods are optional. */
    public interface Listener {
        /** New current song (null if the queue is empty). direction: +1 next, -1 prev, 0 jump. */
        default void onTrackChanged(Song song, int direction) { }
        default void onDetailsChanged(Song song) { }
        /** Playing or paused. */
        default void onPlayStateChanged(boolean playing) { }
        /** Queue items or order changed. */
        default void onQueueChanged() { }
        /** Shuffle or repeat mode changed. */
        default void onShuffleRepeatChanged() { }
        /** The user moved to a new position in the current song. */
        default void onSeeked(int ms) { }
    }

    private static final String TAG = "Player";
    private static final int RESTART_MS = 3000, SAVE_EVERY_MS = 30000, SEEK_TICK_MS = 200, PROGRESS_MS = 1000;
    /** A song counts as played after half its length or this long, whichever comes first. */
    private static final int PLAYED_MS = 30000, TRANSITION_KEEP_MS = 10000;
    private static Player instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** prefs holds the queue; place holds only the index and position, saved often (a small file to rewrite). */
    private final SharedPreferences prefs, place, settings;
    private final AudioManager audio;
    private final Engine engine;
    private final int sessionId;
    private Queue q = new Queue();
    private Queue beforePreview;
    private Song preview;
    private int beforePosition, beforeCategory;
    private long interruptedSong;
    private final long interruptedAt;
    private final ArrayList<Listener> listeners = new ArrayList<>();

    private boolean playing, restored, resumeOnFocus, ducked, debugMute;
    private int category = CATEGORY_ALBUM;
    private int pendingSeek;          // position to apply when the engine opens a restored song
    private boolean pendingExact;     // pendingSeek must land exactly (listen-together)
    /** A song is opening in the background: openPlay = start it when ready. openGen cancels older opens. */
    private boolean opening, openPlay;
    private int openGen;
    /** Saves run in order on one background thread (building the id lists costs time on long queues). */
    private static final java.util.concurrent.ExecutorService SAVE = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "player-save");
        t.setDaemon(true);
        return t;
    });
    private int errorsInRow;
    private long serverDiedAt;        // last restart of the system media service (elapsedRealtime)
    /** Play was pressed before the last session was restored (app just started): play once it is. */
    private boolean playAfterRestore;
    private int seekDir, seekTicks;
    private AudioFocusRequest focus;
    private boolean transientLoss, callMode, manualRejoin;
    private Runnable stopModeWatch;
    PlaybackService service;          // set by the service while it runs
    private boolean serviceStarting;
    private float speed = 1f;
    private int rgMode;               // ReplayGain: 0 off, 1 track, 2 album
    private float rgPreamp;           // dB for files without ReplayGain tags
    private final java.util.HashSet<String> rgAsked = new java.util.HashSet<>();   // tag reads already started
    private Song statsSong;           // the song whose play is being counted
    private boolean statsDone;
    private long statsPlayedMs, statsLastTick;
    private Song transFrom, transTo;  // song change waiting to see if the new song is kept 10 s
    private boolean transFromListened;
    private long transPlayedMs;
    private Toast toast;

    private Player(Context c) {
        app = c.getApplicationContext();
        prefs = app.getSharedPreferences("player", Context.MODE_PRIVATE);
        place = app.getSharedPreferences("player_place", Context.MODE_PRIVATE);
        interruptedSong = place.getLong("playing_song", 0);
        interruptedAt = place.getLong("playing_time", 0);
        audio = app.getSystemService(AudioManager.class);
        int sid = audio.generateAudioSessionId();
        sessionId = sid > 0 ? sid : 0;
        engine = new Engine(app, this, sessionId);
        debugMute = prefs.getBoolean("debug_mute", false);
        settings = Prefs.get(app);
        readSettings();
        settings.registerOnSharedPreferenceChangeListener(settingsListener);
        Eq.get(app).attach(sessionId);
        SleepTimer.get(app).addListener(this::updateNext);
        AudioOutputs.get(app).addListener(this::onOutputChanged);
        Library.get().addListener(this::restore);
        if (Library.hasPermission(app)) Library.get().load(app, null);
    }

    /** Creates the player (once) and starts restoring the last session. */
    public static Player init(Context c) {
        if (instance == null) instance = new Player(c);
        return instance;
    }

    /** The player; init() must have been called first. */
    public static Player get() {
        if (instance == null) throw new IllegalStateException("Player.init(context) not called");
        return instance;
    }

    /** Adds a listener. */
    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }

    /** Removes a listener. */
    public void removeListener(Listener l) { listeners.remove(l); }

    // ---- Playback control ----

    /** Replaces the queue with list and plays item index (album category). */
    public void play(List<Song> list, int index) { play(list, index, CATEGORY_ALBUM); }

    /** Replaces the queue with list and plays item index; category is CATEGORY_ALBUM or CATEGORY_FOLDER. */
    public void play(List<Song> list, int index, int category) {
        if (remote != null && index >= 0 && index < list.size() && remote.onPlay(list.get(index))) return;
        takeSoundBack();
        setList(list, index, category, 0);
    }

    private void setList(List<Song> list, int index, int cat, int direction) {
        if (beforePreview != null && !list.contains(preview)) {
            q = beforePreview;
            forgetPreview();
            fireModes();
        }
        category = cat;
        q.set(list, index);
        restored = true;
        fireQueue();
        open(true, 0, direction);
    }

    /** A shared file gets a temporary queue. Keep it out of saved playlists and Huddle. */
    public void preview(Song song) {
        if (!song.isPreview() || Huddle.active()) return;
        pause();
        if (beforePreview == null) {
            beforePreview = q;
            beforePosition = getPosition();
            beforeCategory = category;
        } else deletePreviewFile();
        preview = song;
        q = new Queue();
        setList(Collections.singletonList(song), 0, CATEGORY_ALBUM, 0);
        fireModes();
    }

    private void deletePreviewFile() {
        java.io.File file = new java.io.File(preview.path);
        SAVE.execute(file::delete);
    }

    private void forgetPreview() {
        deletePreviewFile();
        preview = null;
        beforePreview = null;
    }

    public void endPreview() {
        if (beforePreview == null) return;
        pause();
        q = beforePreview;
        category = beforeCategory;
        forgetPreview();
        fireQueue();
        fireModes();
        open(false, beforePosition, 0);
    }

    /** Plays if paused, pauses if playing. */
    public void toggle() { if (playing) pause(); else resume(); }

    /** Starts or continues playback of the current song. */
    public void resume() {
        if (remote != null && (transientLoss || callMode)) {
            if (!takeSoundBack()) {
                Diag.log("sound", "play refused, call=" + callMode + " mode=" + audio.getMode());
                if (!byListener) message("Another app is using the sound");
                return;
            }
            resumeOnFocus = manualRejoin = false;
            if (remote.onInterruption(false)) return;     // a listener follows the host again
        }
        if (manualRejoin) {
            manualRejoin = false;
            if (remote != null && remote.onInterruption(false)) return;
        }
        if (remote("play", 0)) return;
        if (q.current() == null) { if (!restored) playAfterRestore = true; return; }
        if (opening) { openPlay = true; return; }   // starts when it is ready
        if (!engine.hasSong()) { open(true, pendingSeek, 0); return; }
        if (!requestFocus()) return;
        if (remote == null || !remote.deferStart()) engine.start(fadeOnPause());
        setPlaying(true);
    }

    /** Pauses playback. */
    public void pause() {
        if (remote("pause", 0)) return;
        interruptedSong = 0;
        resumeOnFocus = false;
        playAfterRestore = false;
        pauseInternal();
    }

    private boolean byListener;

    /** Runs a command from a listener. It never takes the sound from another app on this phone. */
    public void forListener(Runnable command) {
        byListener = true;
        try { command.run(); } finally { byListener = false; }
    }

    /** The user chose to play here, so another app gives up the sound. A call keeps it. False if still blocked. */
    private boolean takeSoundBack() {
        if (remote == null || !transientLoss && !callMode) return true;
        return !byListener && !callMode && audio.getMode() == AudioManager.MODE_NORMAL && askForFocus();
    }

    private void pauseInternal() {
        openPlay = false;
        engine.pause(fadeOnPause() && playing);
        setPlaying(false);
        savePosition();
    }

    /** The service could not show its notification (Android 12+, from the background): pause here only. */
    void pauseNoNotification() {
        resumeOnFocus = false;
        pauseInternal();
    }

    /** True while paused by a call (or other short interruption) that resumes when it ends. */
    boolean resumePending() { return resumeOnFocus; }

    /** Do not resume when the interruption ends (headphones were unplugged meanwhile). */
    void cancelResume() {
        resumeOnFocus = false;
        if (remote != null && (transientLoss || callMode) && remote.waitForHost()) manualRejoin = true;
    }

    /** Stop immediately, keeping the queue and position for the next explicit play. */
    void stopFromNotification() {
        interruptedSong = 0;
        stopSeek();
        remote("pause", 0);
        resumeOnFocus = false;
        openPlay = false;
        engine.pause(false);
        setPlaying(false);
        savePosition();
        if (focus != null) audio.abandonAudioFocusRequest(focus);
        if (ducked) {
            ducked = false;
            applyVolume();
        }
    }

    private boolean fadeOnPause() {
        return settings.getBoolean(Prefs.FADE_ON_PAUSE, true) && !syncActive();   // silent mode: volume is 0 anyway
    }

    /** True while listening together. Crossfade, fades and the user speed are off then, so all phones
     *  hear the same thing. Never call this from the constructor (Huddle.get() calls Player.init()). */
    @Override public boolean syncActive() {
        if (instance != this) return false;         // still being built: Huddle.get() would loop back here
        return dev.player.huddle.Huddle.get(app).role() != dev.player.huddle.Huddle.IDLE;
    }

    /** ReplayGain volume factor for a song (see Engine.Callback). Logs what it chose. */
    @Override public float songGain(Song s) {
        if (rgMode == ReplayGain.OFF || s == null) return 1f;
        Tags t = null;
        if (s.path != null && !s.path.isEmpty()) {
            t = TagReader.cached(s.path);
            if (t == null && rgAsked.add(s.path)) { // not read yet: untagged level for now, the real one in a moment
                if (rgAsked.size() > 200) { rgAsked.clear(); rgAsked.add(s.path); }
                TagReader.read(s, x -> engine.refreshGains());
                return ReplayGain.volume(ReplayGain.compute(null, rgMode, rgPreamp).db, Eq.get(app).headroom());
            }
        }
        ReplayGain.Result r = ReplayGain.compute(t, rgMode, rgPreamp);
        float head = Eq.get(app).headroom();
        float v = ReplayGain.volume(r.db, head);
        Log.i(TAG, String.format(java.util.Locale.US,
                "ReplayGain %s \"%s\": %s gain=%.2f peak=%.3f -> %.2f dB%s, headroom %.0f dB, volume x%.4f",
                rgMode == ReplayGain.ALBUM ? "album" : "track", s.title, r.tagged ? "tagged" : "untagged (preamp)",
                r.tagged ? r.tagDb : rgPreamp, r.peak, r.db, r.peakLimited ? " (peak limited)" : "", head, v));
        return v;
    }

    /** Skips to the next song (wraps at the end). */
    public void next() {
        if (remote("next", 0)) return;
        int i = q.nextIndex(true);
        if (i < 0) return;
        q.index = i;
        open(wantsPlay(), 0, +1);
    }

    /** Playing, or a song is opening that will play when ready (a skip then keeps playing). */
    private boolean wantsPlay() { return playing || (opening && openPlay); }

    /** Restarts the song if past 3 s, otherwise goes to the previous song. */
    public void prev() {
        if (remote("prev", 0)) return;
        if (getPosition() > RESTART_MS) { seekTo(0); return; }
        previousSong();
    }

    /** Goes to the previous song (wraps at the start), never just restarts. */
    public void previousSong() {
        if (remote("prev", 0)) return;
        int i = q.prevIndex();
        if (i < 0) return;
        q.index = i;
        open(wantsPlay(), 0, -1);
    }

    /** Jumps to item i of the queue and plays it. */
    public void playAt(int i) {
        if (i < 0 || i >= q.order.size()) return;
        q.index = i;
        open(true, 0, 0);
    }

    /** Seeks within the current song. */
    public void seekTo(int ms) {
        if (remote("seek", ms)) return;
        if (!engine.hasSong()) { pendingSeek = Math.max(0, ms); pendingExact = false; return; }
        engine.seekTo(Math.max(0, Math.min(ms, Math.max(0, engine.duration() - 500))));
        if (service != null) service.updateState();
        savePosition();
        for (Listener l : new ArrayList<>(listeners)) l.onSeeked(ms);
    }

    /** Current position in ms. */
    public int getPosition() { return engine.hasSong() ? engine.position() : pendingSeek; }

    /** Length of the current song in ms. */
    public int getDuration() {
        if (engine.hasSong()) return engine.duration();
        Song s = q.current();
        return s == null ? 0 : s.duration;
    }

    /** True while playing. */
    public boolean isPlaying() { return playing; }

    public static boolean playbackActive() { return instance != null && (instance.wantsPlay() || instance.resumePending()); }

    /** The current song, or null. */
    public Song getCurrent() { return q.current(); }

    /** The queue in play order (read-only view). */
    public List<Song> getQueue() { return Collections.unmodifiableList(q.order); }

    /** Index of the current song in getQueue(), or -1. */
    public int getIndex() { return q.index; }

    // ---- Queue editing ----

    /** Moves a queue item from one position to another. */
    public void moveQueueItem(int from, int to) {
        int n = q.order.size();
        if (from < 0 || from >= n || to < 0 || to >= n || from == to) return;
        q.move(from, to);
        afterQueueEdit();
    }

    /** Removes a queue item; if it was playing, the next one starts. */
    public void removeQueueItem(int i) {
        if (i < 0 || i >= q.order.size()) return;
        if (q.order.get(i) == preview) { endPreview(); return; }
        boolean wasCurrent = q.remove(i);
        fireQueue();
        if (wasCurrent) open(wantsPlay(), 0, 0);
        else { updateNext(); save(); }
    }

    /** Inserts a song right after the current one. */
    public void playNext(Song s) {
        boolean wasEmpty = q.order.isEmpty();
        q.insertNext(s);
        if (wasEmpty) { fireQueue(); open(false, 0, 0); return; }
        afterQueueEdit();
    }

    private void afterQueueEdit() {
        fireQueue();
        updateNext();
        save();
    }

    // ---- Modes ----

    /** Turns shuffle on or off; turning it off brings back the original order. */
    public void setShuffle(boolean on) {
        if (on == q.shuffle) return;
        q.setShuffle(on);
        fireModes();
        afterQueueEdit();
    }

    /** True if shuffle is on. */
    public boolean getShuffle() { return q.shuffle; }

    /** Cycles repeat: off, all, one. Returns the new mode. */
    public int cycleRepeat() {
        q.repeat = (q.repeat + 1) % 3;
        engine.setLooping(q.repeat == REPEAT_ONE);
        updateNext();
        fireModes();
        save();
        return q.repeat;
    }

    /** REPEAT_OFF, REPEAT_ALL or REPEAT_ONE. */
    public int getRepeat() { return q.repeat; }

    /** CATEGORY_ALBUM or CATEGORY_FOLDER for the current list. */
    public int getCategory() { return category; }

    // ---- Category jumps ----

    /** Plays the first song of the next album or folder in library order. */
    public void nextCategory() { jumpCategory(+1); }

    /** Plays the first song of the previous album or folder in library order. */
    public void prevCategory() { jumpCategory(-1); }

    private void jumpCategory(int dir) {
        Song cur = q.current();
        Library lib = Library.get();
        if (cur == null) return;
        List<Song> songs;
        if (category == CATEGORY_FOLDER) {
            List<Folder> all = lib.folders();
            int i = all.indexOf(lib.folderOf(cur));
            if (all.isEmpty() || i < 0) return;
            songs = all.get(Math.floorMod(i + dir, all.size())).songs;
        } else {
            List<Album> all = lib.albums();
            int i = all.indexOf(lib.albumOf(cur));
            if (all.isEmpty() || i < 0) return;
            songs = all.get(Math.floorMod(i + dir, all.size())).songs;
        }
        setList(songs, 0, category, dir);   // with shuffle on, the first song stays first
    }

    // ---- Hold-to-seek ----

    /** Starts seeking forward while a button is held. */
    public void startSeekFastForward() { startSeek(+1); }

    /** Starts seeking backward while a button is held. */
    public void startSeekRewind() { startSeek(-1); }

    /** Stops hold-to-seek. */
    public void stopSeek() {
        seekDir = 0;
        main.removeCallbacks(seekTick);
    }

    private void startSeek(int dir) {
        stopSeek();
        if (q.current() == null) return;
        seekDir = dir;
        seekTicks = 0;
        main.post(seekTick);
    }

    private final Runnable seekTick = new Runnable() {
        @Override public void run() {
            if (seekDir == 0) return;
            seekTicks++;
            int step = Math.min(1000 + 250 * seekTicks, 15000);   // 1.25 s, speeding up to 15 s
            int pos = getPosition() + seekDir * step;
            int dur = getDuration();
            if (seekDir > 0 && dur > 0 && pos >= dur - 500) { seekTo(dur - 500); stopSeek(); return; }
            seekTo(Math.max(0, pos));
            if (seekDir < 0 && pos <= 0) { stopSeek(); return; }
            main.postDelayed(this, SEEK_TICK_MS);
        }
    };

    // ---- Sound settings ----

    /** Playback speed 0.5 - 2.0 (saved in Prefs.SPEED). */
    public void setSpeed(float s) {
        s = Math.max(0.5f, Math.min(2f, Math.round(s * 100f) / 100f));
        settings.edit().putFloat(Prefs.SPEED, s).apply();   // the listener applies it
    }

    /** Current playback speed. */
    public float getSpeed() { return speed; }

    float sessionSpeed() { return engine.sessionSpeed(); }

    @Override public void onClockChanged() {
        if (service != null) service.refreshClock();
    }

    /** The audio session shared by both internal players (for effects and visualizers). */
    public int getAudioSessionId() { return sessionId; }

    /** Volume factor for the sleep timer fade, 0..1. */
    public void setTimerVolume(float v) { engine.setMaster(v); }

    /** Sleep timer ran out: stop now (no extra fade) and put the volume back. */
    public void sleepNow() {
        resumeOnFocus = false;
        engine.pause(false);
        setPlaying(false);
        engine.setMaster(1f);
        savePosition();
    }

    private void readSettings() {
        speed = Math.max(0.5f, Math.min(2f, settings.getFloat(Prefs.SPEED, 1f)));
        engine.setUserSpeed(speed);
        engine.setCrossfade(Math.max(0, Math.min(12000, settings.getInt(Prefs.CROSSFADE_MS, 0))));
        engine.setGapless(settings.getBoolean(Prefs.GAPLESS, true));
        rgMode = Math.max(0, Math.min(2, settings.getInt(Prefs.REPLAY_GAIN, 0)));
        rgPreamp = Math.max(-15f, Math.min(12f, settings.getFloat(Prefs.REPLAY_GAIN_PREAMP, 0f)));
        Eq.get(app).setHeadroom(rgMode == ReplayGain.OFF ? 0 : ReplayGain.HEADROOM_DB);
        engine.refreshGains();
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener = (sp, key) -> {
        if (Prefs.SPEED.equals(key) || Prefs.CROSSFADE_MS.equals(key) || Prefs.GAPLESS.equals(key)
                || Prefs.REPLAY_GAIN.equals(key) || Prefs.REPLAY_GAIN_PREAMP.equals(key)) {
            readSettings();
            if (service != null) service.updateState();
        }
    };

    private void onOutputChanged(String oldKey, String newKey) {
        // Headphones gone (also during a call): never resume on the loudspeaker afterwards.
        if (AudioOutputs.isHeadset(oldKey) && !AudioOutputs.isHeadset(newKey)) cancelResume();
        // Only while the notification is still up: Android 12+ will not let a background app bring it back.
        if (AudioOutputs.isHeadset(newKey) && !AudioOutputs.isHeadset(oldKey) && !playing
                && q.current() != null && settings.getBoolean(Prefs.RESUME_ON_HEADSET, false)
                && service != null && service.isForeground()) {
            Log.i(TAG, "headphones connected, resuming");
            resume();
        }
    }

    // ---- Listen-together (Huddle) hooks ----

    /** Takes over the controls while this phone follows another phone. */
    public interface Remote {
        /** cmd is play, pause, next, prev or seek (arg = ms). Return true to stop the normal action. */
        boolean onCommand(String cmd, int arg);
        /** Wait for a shared start time instead of playing immediately. */
        default boolean deferStart() { return false; }
        default boolean canChain() { return true; }
        default boolean waitForHost() { return false; }
        /** True if the host controls playback on this phone. */
        default boolean onInterruption(boolean held) { return false; }
        /** The user picked a song to play. Return true to stop the normal action. */
        default boolean onPlay(Song s) { return false; }
    }

    private Remote remote;

    /** Sets or clears (null) the control hook. */
    public void setRemote(Remote r) {
        if (remote == r) return;
        if (stopModeWatch != null) { stopModeWatch.run(); stopModeWatch = null; }
        if (remote != null && remote.waitForHost()) resumeOnFocus = false;
        remote = r;
        callMode = manualRejoin = false;
        if (r != null && android.os.Build.VERSION.SDK_INT >= 31) watchCallMode();
        if (r != null && transientLoss) r.onInterruption(true);
    }

    // A voice call may change the output route before Android takes or restores audio focus.
    @android.annotation.TargetApi(31)
    private void watchCallMode() {
        AudioManager.OnModeChangedListener listener = mode -> {
            if (remote == null) return;
            boolean call = mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_RINGTONE;
            if (callMode == call) return;
            callMode = call;
            if (call) interruptAudio();
            else returnToAudio();
        };
        audio.addOnModeChangedListener(app.getMainExecutor(), listener);
        stopModeWatch = () -> audio.removeOnModeChangedListener(listener);
        listener.onModeChanged(audio.getMode());
    }

    public boolean syncBlocked() {
        return remote != null && (transientLoss || callMode || manualRejoin);
    }

    private boolean remote(String cmd, int arg) { return remote != null && remote.onCommand(cmd, arg); }

    /** Replaces the queue with list (no shuffle, no repeat) and opens item index at posMs. No hook. */
    public void syncOpen(List<Song> list, int index, int posMs, boolean play) {
        if (beforePreview != null) forgetPreview();
        category = CATEGORY_ALBUM;
        q.shuffle = false;
        q.repeat = REPEAT_OFF;
        q.set(list, index);
        restored = true;
        fireQueue();
        fireModes();
        openNow(play, posMs, 0);         // at once (not in the background): the clock sync expects it
    }

    /** Adds a song after the current one without the hook, so it plays gaplessly next. */
    public void syncSetNext(Song s) {
        while (q.order.size() > q.index + 1) q.remove(q.order.size() - 1);
        if (s != null) q.insertNext(s);
        afterQueueEdit();
    }

    public int speakerLeadMs() { return engine.speakerLeadMs(); }
    public android.media.AudioDeviceInfo speakerOutput() { return engine.speakerOutput(); }
    public boolean speakerReady() { return engine.primed(); }
    public boolean startPrepared(long timeNs) { return engine.releaseAt(timeNs); }

    /** Start on a common clock, with time to fill the speaker buffer. */
    public boolean syncStartAt(int position, long timeNs) {
        if (opening || !engine.exact() || !engine.hasSong() || (!playing && !requestFocus())) return false;
        if (!engine.startAt(Math.max(0, position), timeNs)) return false;
        setPlaying(true);
        return true;
    }

    /** Plays or pauses without the hook. */
    public void syncPlay(boolean on) {
        if (opening) { openPlay = on; if (!on && playing) pauseInternal(); return; }
        if (on == playing) return;
        if (!on) { pauseInternal(); return; }
        if (q.current() == null || !engine.hasSong() || !requestFocus()) return;
        engine.start(false);              // no fade: the other phones must hear the same thing
        setPlaying(true);
    }

    /** Seeks to the exact position without the hook. */
    public void syncSeek(int ms) {
        if (opening) { pendingSeek = Math.max(0, ms); pendingExact = true; return; }
        if (!engine.hasSong()) return;
        engine.seekExact(Math.max(0, Math.min(ms, Math.max(0, engine.duration() - 50))));
        if (service != null) service.updateState();
    }

    /** Small speed change (for example 0.98 to 1.02) to stay in time with other phones. */
    public void syncSpeed(float s) { engine.setSyncSpeed(s); }

    /** Listening together: play through the exact player (knows which sample is heard when). */
    public void setExact(boolean on) {
        if (on == engine.exact()) return;
        // A host can have Play selected while the engine is still waiting for listeners.
        engine.setExact(on, playing);
        if (service != null) service.updateState();
        // Switching engines cancels an in-flight open, including a return from a voice note.
        if (opening) open(openPlay, pendingSeek, 0);
        else updateNext();
    }

    /** Media time in microseconds at the supplied System.nanoTime, or -1 when unavailable. */
    public long mediaTimeUs(long now) { return engine.mediaTimeUs(now); }

    // ---- Debug ----

    /** Debug only: plays silently and never takes audio focus. Saved across restarts. */
    /** True while the silent test mode is on. */
    public boolean isDebugMute() { return debugMute; }

    public void setDebugMute(boolean on) {
        debugMute = on;
        prefs.edit().putBoolean("debug_mute", on).apply();
        applyVolume();
        if (service != null) service.setSessionActive(!on);
        Log.i(TAG, "debug mute " + on);
    }

    // ---- Internals ----

    /**
     * Opens the current queue item in the background, optionally playing, and tells listeners when it is
     * ready (the main thread never waits for the file). A newer open or a sync open cancels it.
     */
    private void open(boolean play, int posMs, int direction) {
        Song s = q.current();
        if (s == null) { openNow(play, posMs, direction); return; }
        final int gen = ++openGen;
        opening = true;
        openPlay = play;
        pendingSeek = Math.max(0, posMs);
        pendingExact = false;
        engine.loadAsync(s, ok -> {
            if (gen != openGen) return;
            opening = false;
            if (!ok) { skipBroken(openPlay, direction, s); return; }
            int pos = pendingSeek;
            boolean exact = pendingExact;
            pendingSeek = 0;
            pendingExact = false;
            opened(s, openPlay, pos, exact, direction);
        });
    }

    /** Opens the current queue item on this thread (blocks while the file opens), optionally playing. */
    private void openNow(boolean play, int posMs, int direction) {
        openGen++;
        opening = false;
        Song s = q.current();
        pendingSeek = 0;
        pendingExact = false;
        if (s == null) {
            engine.release();
            setPlaying(false);
            fireTrack(null, direction);
            save();
            return;
        }
        if (!engine.load(s)) { skipBroken(play, direction, s); return; }
        opened(s, play, posMs, false, direction);
    }

    private void opened(Song s, boolean play, int posMs, boolean exact, int direction) {
        errorsInRow = 0;
        engine.setLooping(q.repeat == REPEAT_ONE);
        applyVolume();
        if (posMs > 0) { if (exact) engine.seekExact(posMs); else engine.seekTo(posMs); }
        fireTrack(s, direction);
        if (play && requestFocus()) {
            if (remote == null || !remote.deferStart()) engine.start(false);
            setPlaying(true);
        } else {
            setPlaying(false);
        }
        updateNext();
        save();
    }

    private void skipBroken(boolean play, int direction, Song bad) {
        if (++errorsInRow >= q.order.size()) {
            errorsInRow = 0;
            setPlaying(false);
            fireTrack(q.current(), direction);
            message("Can't play any song in this list");
            return;
        }
        if (bad != null) message("Can't play \u201c" + bad.title + "\u201d, skipped");
        q.index = direction < 0 ? q.prevIndex() : q.nextIndex(true);
        open(play, 0, direction);
    }

    public void refreshNext() { if (!opening) updateNext(); }

    private void updateNext() {
        if (!engine.hasSong()) return;
        if (remote != null && !remote.canChain()) { engine.setNext(null); return; }
        boolean stopAfter = SleepTimer.get(app).isAfterSong();
        int n = q.repeat == REPEAT_ONE || stopAfter ? -1 : q.nextIndex(false);
        engine.setNext(n >= 0 ? q.order.get(n) : null);
    }

    @Override public void onCompleted(Song switchedTo) {
        int n = q.nextIndex(false);
        if (switchedTo != null) {
            q.index = n >= 0 && q.order.get(n) == switchedTo ? n : Math.max(0, q.order.indexOf(switchedTo));
            // Gapless playback and crossfades switch songs without calling setPlaying.
            main.removeCallbacks(progressTick);
            if (playing) main.postDelayed(progressTick, PROGRESS_MS);
            fireTrack(switchedTo, +1);
            updateNext();
            save();
        } else if (remote != null && !remote.canChain() && remote.waitForHost()) {
            setPlaying(false);
        } else if (SleepTimer.get(app).isAfterSong()) {   // sleep timer: stop, ready at the next song
            if (n >= 0) { q.index = n; open(false, 0, +1); } else { engine.seekTo(0); setPlaying(false); }
            savePosition();
            SleepTimer.get(app).onSongEnded();
        } else if (n >= 0) {
            q.index = n;
            open(true, 0, +1);
        } else {                          // end of queue, repeat off: stop at the start of the last song
            engine.seekTo(0);
            setPlaying(false);
            savePosition();
        }
    }

    @Override public void onError() {
        boolean wasPlaying = playing;
        skipBroken(wasPlaying, +1, q.current());
    }

    /** The system media service restarted: open the same song again where it was, with a new equalizer. */
    @Override public void onServerDied(int posMs) {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean again = now - serverDiedAt < 10000;
        serverDiedAt = now;
        if (again || q.current() == null) { onError(); return; }   // keeps failing: skip as before
        Log.w(TAG, "media service restarted, reopening at " + posMs + " ms");
        Eq.get(app).recreate();
        open(playing, posMs, 0);
    }

    private void message(String text) {
        if (toast != null) toast.cancel();
        toast = Toast.makeText(app, text, Toast.LENGTH_SHORT);
        toast.show();
    }

    private void setPlaying(boolean on) {
        main.removeCallbacks(saveTick);
        main.removeCallbacks(progressTick);
        statsLastTick = 0;
        if (on) {
            main.postDelayed(saveTick, SAVE_EVERY_MS);
            main.postDelayed(progressTick, PROGRESS_MS);
            ensureService();
        }
        if (on == playing) { if (service != null) service.updateState(); return; }
        playing = on;
        if (on) savePosition();
        else if (!opening && !resumeOnFocus) interruptedSong = 0;
        for (Listener l : new ArrayList<>(listeners)) l.onPlayStateChanged(on);
    }

    private final Runnable saveTick = new Runnable() {
        @Override public void run() {
            savePosition();
            if (playing) main.postDelayed(this, SAVE_EVERY_MS);
        }
    };

    /** Counts a play once per song, after half its length or 30 s of actual listening. */
    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            Song s = q.current();
            long now = android.os.SystemClock.elapsedRealtime();
            if (s != statsSong) {
                if (transTo != null && transTo == statsSong) recordTransition(transFrom, transTo, false); // skipped < 10 s
                transTo = null;
                if (statsSong != null && s != null) {
                    transFrom = statsSong;
                    transTo = s;
                    transFromListened = statsDone;
                    transPlayedMs = 0;
                }
                statsSong = s; statsDone = false; statsPlayedMs = 0; statsLastTick = 0;
            }
            long step = statsLastTick > 0 ? Math.min(2 * PROGRESS_MS, now - statsLastTick) : 0;
            if (transTo != null && s == transTo) {
                transPlayedMs += step;
                if (transPlayedMs >= TRANSITION_KEEP_MS) { recordTransition(transFrom, transTo, transFromListened); transTo = null; }
            }
            if (s != null && !statsDone && !s.isExternal()) {
                statsPlayedMs += step;
                int dur = getDuration();
                long need = dur > 0 ? Math.min(dur / 2, PLAYED_MS) : PLAYED_MS;
                if (statsPlayedMs * speed >= need) {             // real listening time, not position
                    statsDone = true;
                    Stats.get(app).onPlayed(s.id);
                    Log.i(TAG, "counted play of " + s.title);
                }
            }
            statsLastTick = now;
            if (transTo != null || (s != null && !s.isExternal() && !statsDone)) {
                main.postDelayed(this, PROGRESS_MS);
            }
        }
    };

    /**
     * Smart playlists: from -> to is a song change; listened = "from" played past half or 30 s, and
     * "to" was not skipped within 10 s. Songs shared from another phone are skipped.
     */
    private void recordTransition(Song from, Song to, boolean listened) {
        if (from == null || to == null || from.isExternal() || to.isExternal()) return;
        Stats.get(app).onTransition(from.id, to.id, listened);
    }

    private void ensureService() {
        if (service != null || serviceStarting) return;
        serviceStarting = true;
        try {
            app.startForegroundService(new Intent(app, PlaybackService.class));
        } catch (RuntimeException e) {
            serviceStarting = false;
            Log.w(TAG, "cannot start service", e);
            // Android 12+ from the background: do not play without the notification.
            if (e instanceof IllegalStateException) main.post(this::pauseNoNotification);
        }
    }

    void attach(PlaybackService s) { service = s; serviceStarting = false; }

    static PlaybackService currentService() { return instance == null ? null : instance.service; }

    void detach(PlaybackService s) { if (service == s) service = null; serviceStarting = false; }

    // ---- Audio focus ----

    private boolean requestFocus() {
        return !syncBlocked() && askForFocus();
    }

    private boolean askForFocus() {
        if (debugMute) return true;
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setWillPauseWhenDucked(true)       // we duck ourselves
                    .setOnAudioFocusChangeListener(this::onFocusChange, main)
                    .build();
        }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false;
        // Android sends no "gain" event for a request that it grants at once. Without this the old
        // interruption stayed, and every Play in the next Huddle was refused.
        transientLoss = false;
        ducked = false;                 // focus is ours again: back to full volume
        applyVolume();
        return true;
    }

    private void interruptAudio() {
        if (wantsPlay()) {
            resumeOnFocus = true;
            pauseInternal();
        }
        if (remote != null) remote.onInterruption(true);
    }

    private void returnToAudio() {
        if (syncBlocked() || transientLoss) return;
        boolean resume = resumeOnFocus;
        resumeOnFocus = false;
        // A listener must never send Play to the group when a call ends.
        if (remote != null && remote.onInterruption(false)) return;
        if (resume) resume();
    }

    private void onFocusChange(int change) {
        Diag.log("sound", change == AudioManager.AUDIOFOCUS_GAIN ? "back"
                : change == AudioManager.AUDIOFOCUS_LOSS ? "taken by another app"
                : change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ? "taken for a moment" : "lower for a moment");
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN:
                ducked = false;
                applyVolume();
                if (transientLoss) {
                    transientLoss = false;
                    returnToAudio();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                transientLoss = false;
                resumeOnFocus = false;
                if (remote != null && remote.waitForHost() && !callMode) {
                    manualRejoin = true;
                    remote.onInterruption(true);
                }
                ducked = false;           // the pause fades at the old level; the next play is at full volume
                pauseInternal();
                audio.abandonAudioFocusRequest(focus);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                transientLoss = true;
                interruptAudio();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                ducked = true;
                applyVolume();
                break;
        }
    }

    private final android.animation.ValueAnimator voiceFade = new android.animation.ValueAnimator();
    private float voiceGain = 1f;
    private float voiceLevel = 1f;

    /** The music level while someone talks: 1 is normal and 0 is silent. */
    public void dimForVoice(float level) {
        if (voiceLevel == level) return;
        boolean down = level < voiceLevel;
        voiceLevel = level;
        voiceFade.cancel();
        voiceFade.removeAllUpdateListeners();
        voiceFade.setFloatValues(voiceGain, level);
        voiceFade.setDuration(down ? 75 : 260);
        voiceFade.addUpdateListener(a -> {
            voiceGain = (float) a.getAnimatedValue();
            applyVolume();
        });
        voiceFade.start();
    }

    private float huddleTrim = 1f;

    /** Fine adjustment between two Android media volume steps. Independent of speech and focus fades. */
    public void setHuddleTrim(float trim) {
        if (huddleTrim == trim) return;
        huddleTrim = trim;
        applyVolume();
    }

    private void applyVolume() {
        engine.setVolume(debugMute ? 0f : huddleTrim * Math.min(voiceGain, ducked ? 0.2f : 1f));
    }

    // ---- Saving and restoring ----

    /** Saves queue, index and position now (also done automatically). */
    public void save() {
        if (beforePreview != null) return;
        final ArrayList<Song> original = new ArrayList<>(q.original);
        final ArrayList<Song> order = q.shuffle ? new ArrayList<>(q.order) : null;
        savePosition();
        final int repeat = q.repeat, cat = category;
        final boolean shuffle = q.shuffle;
        SAVE.execute(() -> {
            prefs.edit()
                    .putString("original", ids(original))
                    .putString("order", order != null ? ids(order) : "")
                    .putBoolean("shuffle", shuffle)
                    .putInt("repeat", repeat)
                    .putInt("category", cat)
                    .apply();
        });
    }

    public void savePosition() {
        if (beforePreview != null || !restored) return;
        final int index = q.index, pos = getPosition();
        Song song = q.current();
        long id = playing && !Huddle.active() && song != null && !song.isExternal() ? song.id : 0;
        long now = System.currentTimeMillis();
        SAVE.execute(() -> place.edit().putInt("index", index).putInt("pos", pos)
                .putLong("playing_song", id).putLong("playing_time", now).apply());
    }

    /** Only a recent system interruption can resume solo music. Huddle restores its own state. */
    public boolean recoverPlayback() {
        long id = interruptedSong;
        long age = System.currentTimeMillis() - interruptedAt;
        if (id == 0 || age < 0 || age > 90000 || Huddle.active() || !Library.hasPermission(app)) return false;
        Library.get().load(app, () -> {
            if (interruptedSong != id || Huddle.active() || wantsPlay()) return;
            interruptedSong = 0;
            if (q.current() != null && q.current().id == id) resume();
            else if (service != null) service.stopSelf();
        });
        return true;
    }

    /** Called after each library load; restores the last session once, paused. */
    private void restore() {
        if (restored) return;
        restored = true;
        Library lib = Library.get();
        List<Song> original = songs(lib, prefs.getString("original", ""));
        boolean play = playAfterRestore;
        playAfterRestore = false;
        if (original.isEmpty()) return;
        boolean shuffle = prefs.getBoolean("shuffle", false);
        List<Song> order = shuffle ? songs(lib, prefs.getString("order", "")) : original;
        q.shuffle = false;
        q.set(original, 0);
        if (shuffle && order.size() == original.size()) {
            q.shuffle = true;
            q.order.clear();
            q.order.addAll(order);
        } else if (shuffle) {
            q.setShuffle(true);
        }
        q.repeat = prefs.getInt("repeat", REPEAT_OFF);
        category = prefs.getInt("category", CATEGORY_ALBUM);
        // Older versions saved the place with the queue: read it from there once.
        SharedPreferences at = place.contains("index") ? place : prefs;
        q.index = Math.max(0, Math.min(at.getInt("index", 0), q.order.size() - 1));
        fireQueue();
        fireModes();
        open(play, at.getInt("pos", 0), 0);
        Log.i(TAG, "restored " + q.order.size() + " songs at " + q.index);
    }

    private static String ids(List<Song> list) {
        StringBuilder b = new StringBuilder(list.size() * 8);
        for (Song s : list) { if (b.length() > 0) b.append(','); b.append(s.id); }
        return b.toString();
    }

    private static List<Song> songs(Library lib, String csv) {
        ArrayList<Song> out = new ArrayList<>();
        if (csv == null || csv.isEmpty()) return out;
        for (String part : csv.split(",")) {
            try {
                Song s = lib.song(Long.parseLong(part));
                if (s != null) out.add(s);
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    // ---- Events ----

    public void detailsChanged(Song song) {
        if (song == getCurrent()) for (Listener l : new ArrayList<>(listeners)) l.onDetailsChanged(song);
    }

    private void fireTrack(Song s, int dir) {
        for (Listener l : new ArrayList<>(listeners)) l.onTrackChanged(s, dir);
    }

    private void fireQueue() {
        for (Listener l : new ArrayList<>(listeners)) l.onQueueChanged();
    }

    private void fireModes() {
        for (Listener l : new ArrayList<>(listeners)) l.onShuffleRepeatChanged();
    }
}
