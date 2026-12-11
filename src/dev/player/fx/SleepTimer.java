package dev.player.fx;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import dev.player.Prefs;
import dev.player.playback.Player;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Stops the music after a set time, or at the end of the current song. Optionally fades the volume
 * out over the last 30 s (Prefs.SLEEP_FADE). Main thread only.
 *
 * UI: isActive(), remainingMs() and remainingText() for a countdown; addListener() for changes
 * (also called about once a second while running).
 */
public final class SleepTimer {
    public interface Listener { void onSleepTimerChanged(); }

    public static final long FADE_MS = 30_000;
    private static final String TAG = "SleepTimer";
    private static SleepTimer instance;

    private final Context app;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private boolean active, afterSong;
    private long endAt;          // elapsedRealtime when the music stops (timed mode)
    private long lastFire;
    private float volume = 1f;

    private SleepTimer(Context c) { app = c.getApplicationContext(); }

    public static SleepTimer get(Context c) {
        if (instance == null) instance = new SleepTimer(c);
        return instance;
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    /** Stops the music in ms milliseconds. */
    public void start(long ms) {
        active = true;
        afterSong = false;
        endAt = SystemClock.elapsedRealtime() + Math.max(1000, ms);
        Log.i(TAG, "start " + ms + " ms");
        restartTicks();
    }

    /** Stops the music when the current song ends. */
    public void startAfterSong() {
        active = true;
        afterSong = true;
        Log.i(TAG, "after this song");
        restartTicks();
    }

    /** Adds time to a running timer (timed mode only). */
    public void extend(long ms) {
        if (!active || afterSong) return;
        endAt += ms;
        restartTicks();
    }

    /** Turns the timer off and puts the volume back. */
    public void cancel() {
        if (!active) return;
        Log.i(TAG, "cancel");
        stop();
        fire();
    }

    public boolean isActive() { return active; }

    /** True when the timer stops at the end of the current song. */
    public boolean isAfterSong() { return active && afterSong; }

    /** Time left in ms (0 when off). In "after this song" mode, the time left in the song. */
    public long remainingMs() {
        if (!active) return 0;
        if (afterSong) {
            Player p = Player.get();
            float speed = Math.max(0.5f, p.getSpeed());
            return Math.max(0, (long) ((p.getDuration() - p.getPosition()) / speed));
        }
        return Math.max(0, endAt - SystemClock.elapsedRealtime());
    }

    /** "12:34" or "1:02:03" for the countdown, "" when off. */
    public String remainingText() {
        if (!active) return "";
        long s = (remainingMs() + 999) / 1000;
        long hr = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return hr > 0 ? String.format(Locale.US, "%d:%02d:%02d", hr, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
    }

    /** Called by Player when the song ends in "after this song" mode. */
    public void onSongEnded() {
        if (!isAfterSong()) return;
        Log.i(TAG, "song ended, stopping");
        stop();
        fire();
    }

    // ---- internals ----

    private void stop() {
        active = false;
        afterSong = false;
        h.removeCallbacks(tick);
        setVolume(1f);
    }

    private void restartTicks() {
        h.removeCallbacks(tick);
        setVolume(1f);
        fire();
        h.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!active) return;
            long left = remainingMs();
            boolean fade = Prefs.bool(app, Prefs.SLEEP_FADE, true);
            Player p = Player.get();
            if (!afterSong && left <= 0) {
                Log.i(TAG, "time is up");
                active = false;
                h.removeCallbacks(this);
                p.sleepNow();
                volume = 1f;
                fire();
                return;
            }
            boolean inFade = fade && left <= FADE_MS && (!afterSong || p.isPlaying());
            if (inFade && volume == 1f) Log.i(TAG, "fading out, " + left + " ms left");
            setVolume(inFade ? Math.max(0f, left / (float) FADE_MS) : 1f);
            long now = SystemClock.elapsedRealtime();
            if (now - lastFire >= 900) fire();
            long delay = inFade ? 100 : Math.max(50, Math.min(1000, left % 1000 == 0 ? 1000 : left % 1000));
            h.postDelayed(this, delay);
        }
    };

    private void setVolume(float v) {
        if (v == volume) return;
        volume = v;
        Player.get().setTimerVolume(v);
    }

    private void fire() {
        lastFire = SystemClock.elapsedRealtime();
        for (Listener l : new ArrayList<>(listeners)) l.onSleepTimerChanged();
    }
}
