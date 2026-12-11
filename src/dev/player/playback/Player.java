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
    private static final int RESTART_MS = 3000, SAVE_EVERY_MS = 10000, SEEK_TICK_MS = 200;
    private static Player instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final AudioManager audio;
    private final Engine engine;
    private final Queue q = new Queue();
    private final ArrayList<Listener> listeners = new ArrayList<>();

    private boolean playing, restored, resumeOnFocus, ducked, debugMute;
    private int category = CATEGORY_ALBUM;
    private int pendingSeek;          // position to apply when the engine opens a restored song
    private int errorsInRow;
    private int seekDir, seekTicks;
    private AudioFocusRequest focus;
    PlaybackService service;          // set by the service while it runs
    private boolean serviceStarting;

    private Player(Context c) {
        app = c.getApplicationContext();
        prefs = app.getSharedPreferences("player", Context.MODE_PRIVATE);
        audio = app.getSystemService(AudioManager.class);
        engine = new Engine(app, this);
        debugMute = prefs.getBoolean("debug_mute", false);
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
        setList(list, index, category, 0);
    }

    private void setList(List<Song> list, int index, int cat, int direction) {
        category = cat;
        q.set(list, index);
        restored = true;
        fireQueue();
        open(true, 0, direction);
    }

    /** Plays if paused, pauses if playing. */
    public void toggle() { if (playing) pause(); else resume(); }

    /** Starts or continues playback of the current song. */
    public void resume() {
        if (remote("play", 0)) return;
        if (q.current() == null) return;
        if (!engine.hasSong()) { open(true, pendingSeek, 0); return; }
        if (!requestFocus()) return;
        engine.start();
        setPlaying(true);
    }

    /** Pauses playback. */
    public void pause() {
        if (remote("pause", 0)) return;
        resumeOnFocus = false;
        pauseInternal();
    }

    private void pauseInternal() {
        engine.pause();
        setPlaying(false);
        savePosition();
    }

    /** Skips to the next song (wraps at the end). */
    public void next() {
        if (remote("next", 0)) return;
        int i = q.nextIndex(true);
        if (i < 0) return;
        q.index = i;
        open(playing, 0, +1);
    }

    /** Restarts the song if past 3 s, otherwise goes to the previous song. */
    public void prev() {
        if (remote("prev", 0)) return;
        if (getPosition() > RESTART_MS) { seekTo(0); return; }
        int i = q.prevIndex();
        if (i < 0) return;
        q.index = i;
        open(playing, 0, -1);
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
        if (!engine.hasSong()) { pendingSeek = Math.max(0, ms); return; }
        engine.seekTo(Math.max(0, Math.min(ms, Math.max(0, engine.duration() - 500))));
        if (service != null) service.updateState();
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
        boolean wasCurrent = q.remove(i);
        fireQueue();
        if (wasCurrent) open(playing, 0, 0);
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

    // ---- Listen-together (Huddle) hooks ----

    /** Takes over the controls while this phone follows another phone. */
    public interface Remote {
        /** cmd is play, pause, next, prev or seek (arg = ms). Return true to stop the normal action. */
        boolean onCommand(String cmd, int arg);
        /** The user picked a song to play. Return true to stop the normal action. */
        default boolean onPlay(Song s) { return false; }
    }

    private Remote remote;

    /** Sets or clears (null) the control hook. */
    public void setRemote(Remote r) { remote = r; }

    private boolean remote(String cmd, int arg) { return remote != null && remote.onCommand(cmd, arg); }

    /** Replaces the queue with list (no shuffle, no repeat) and opens item index at posMs. No hook. */
    public void syncOpen(List<Song> list, int index, int posMs, boolean play) {
        category = CATEGORY_ALBUM;
        q.shuffle = false;
        q.repeat = REPEAT_OFF;
        q.set(list, index);
        restored = true;
        fireQueue();
        fireModes();
        open(play, posMs, 0);
    }

    /** Adds a song after the current one without the hook, so it plays gaplessly next. */
    public void syncSetNext(Song s) {
        while (q.order.size() > q.index + 1) q.remove(q.order.size() - 1);
        if (s != null) q.insertNext(s);
        afterQueueEdit();
    }

    /** Plays or pauses without the hook. */
    public void syncPlay(boolean on) {
        if (on == playing) return;
        if (!on) { pauseInternal(); return; }
        if (q.current() == null || !engine.hasSong() || !requestFocus()) return;
        engine.start();
        setPlaying(true);
    }

    /** Seeks to the exact position without the hook. */
    public void syncSeek(int ms) {
        if (!engine.hasSong()) return;
        engine.seekExact(Math.max(0, Math.min(ms, Math.max(0, engine.duration() - 50))));
    }

    /** Small speed change (for example 0.98 to 1.02) to stay in time with other phones. */
    public void syncSpeed(float s) { engine.setSpeed(s); }

    /** Exact playback clock (media time anchored to System.nanoTime), or null. */
    public android.media.MediaTimestamp getTimestamp() { return engine.timestamp(); }

    // ---- Debug ----

    /** Debug only: plays silently and never takes audio focus. Saved across restarts. */
    /** True while the silent test mode is on. */
    public boolean isDebugMute() { return debugMute; }

    public void setDebugMute(boolean on) {
        debugMute = on;
        prefs.edit().putBoolean("debug_mute", on).apply();
        applyVolume();
        Log.i(TAG, "debug mute " + on);
    }

    // ---- Internals ----

    /** Opens the current queue item, optionally playing, and tells listeners. */
    private void open(boolean play, int posMs, int direction) {
        Song s = q.current();
        pendingSeek = 0;
        if (s == null) {
            engine.release();
            setPlaying(false);
            fireTrack(null, direction);
            save();
            return;
        }
        if (!engine.load(s)) { skipBroken(play, direction); return; }
        errorsInRow = 0;
        engine.setLooping(q.repeat == REPEAT_ONE);
        applyVolume();
        if (posMs > 0) engine.seekTo(posMs);
        fireTrack(s, direction);
        if (play && requestFocus()) {
            engine.start();
            setPlaying(true);
        } else {
            setPlaying(false);
        }
        updateNext();
        save();
    }

    private void skipBroken(boolean play, int direction) {
        if (++errorsInRow >= q.order.size()) {
            errorsInRow = 0;
            setPlaying(false);
            fireTrack(q.current(), direction);
            return;
        }
        q.index = direction < 0 ? q.prevIndex() : q.nextIndex(true);
        open(play, 0, direction);
    }

    private void updateNext() {
        if (!engine.hasSong()) return;
        int n = q.repeat == REPEAT_ONE ? -1 : q.nextIndex(false);
        engine.setNext(n >= 0 ? q.order.get(n) : null);
    }

    @Override public void onCompleted(Song switchedTo) {
        int n = q.nextIndex(false);
        if (switchedTo != null) {
            q.index = n >= 0 && q.order.get(n) == switchedTo ? n : Math.max(0, q.order.indexOf(switchedTo));
            fireTrack(switchedTo, +1);
            updateNext();
            save();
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
        skipBroken(wasPlaying, +1);
    }

    private void setPlaying(boolean on) {
        main.removeCallbacks(saveTick);
        if (on) {
            main.postDelayed(saveTick, SAVE_EVERY_MS);
            ensureService();
        }
        if (on == playing) { if (service != null) service.updateState(); return; }
        playing = on;
        for (Listener l : new ArrayList<>(listeners)) l.onPlayStateChanged(on);
    }

    private final Runnable saveTick = new Runnable() {
        @Override public void run() {
            savePosition();
            if (playing) main.postDelayed(this, SAVE_EVERY_MS);
        }
    };

    private void ensureService() {
        if (service != null || serviceStarting) return;
        serviceStarting = true;
        try {
            app.startForegroundService(new Intent(app, PlaybackService.class));
        } catch (RuntimeException e) {
            serviceStarting = false;
            Log.w(TAG, "cannot start service", e);
        }
    }

    void attach(PlaybackService s) { service = s; serviceStarting = false; }

    void detach(PlaybackService s) { if (service == s) service = null; serviceStarting = false; }

    // ---- Audio focus ----

    private boolean requestFocus() {
        if (debugMute) return true;
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setWillPauseWhenDucked(true)       // we duck ourselves
                    .setOnAudioFocusChangeListener(this::onFocusChange, main)
                    .build();
        }
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void onFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN:
                ducked = false;
                applyVolume();
                if (resumeOnFocus) { resumeOnFocus = false; resume(); }
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnFocus = false;
                pauseInternal();
                audio.abandonAudioFocusRequest(focus);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (playing) { resumeOnFocus = true; pauseInternal(); }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                ducked = true;
                applyVolume();
                break;
        }
    }

    private void applyVolume() { engine.setVolume(debugMute ? 0f : ducked ? 0.2f : 1f); }

    // ---- Saving and restoring ----

    /** Saves queue, index and position now (also done automatically). */
    public void save() {
        prefs.edit()
                .putString("original", ids(q.original))
                .putString("order", q.shuffle ? ids(q.order) : "")
                .putInt("index", q.index)
                .putInt("pos", getPosition())
                .putBoolean("shuffle", q.shuffle)
                .putInt("repeat", q.repeat)
                .putInt("category", category)
                .apply();
    }

    private void savePosition() {
        prefs.edit().putInt("index", q.index).putInt("pos", getPosition()).apply();
    }

    /** Called after each library load; restores the last session once, paused. */
    private void restore() {
        if (restored) return;
        restored = true;
        Library lib = Library.get();
        List<Song> original = songs(lib, prefs.getString("original", ""));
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
        q.index = Math.max(0, Math.min(prefs.getInt("index", 0), q.order.size() - 1));
        fireQueue();
        fireModes();
        open(false, prefs.getInt("pos", 0), 0);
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
