package dev.player.playback;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dev.player.library.Song;

/**
 * Two MediaPlayers on one shared audio session (so the equalizer covers both): the current one and
 * the next one. With crossfade off they are chained for gapless playback; with crossfade on, the next
 * one starts early and the two volumes ramp across. Also does the short fades on play and pause, and
 * playback speed. Main thread only.
 *
 * Opening, preparing and releasing a MediaPlayer each block for tens of ms, so they run on a worker
 * thread ({@link #IO}); a track change never freezes the screen. The players are made on that thread
 * (it has no Looper), so their events still arrive on the main thread.
 */
final class Engine implements MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {
    interface Callback {
        /** Current song finished, or a crossfade into the next song began. switchedTo = the next player
         *  already took over (gapless or crossfade); null = playback stopped at the end. */
        void onCompleted(Song switchedTo);
        /** The current player failed. */
        void onError();
        /** True while listening together: no crossfade, no user speed (gapless stays). */
        boolean syncActive();
        /** An asynchronous start, seek or pause has reached the player. */
        void onClockChanged();
        /** ReplayGain volume factor (0..1) for a song. Never blocks: if the tags are not read yet it
         *  returns a safe guess, reads them in the background and calls refreshGains() after. */
        float songGain(Song s);
        /** The system media service restarted and took the current player with it. posMs = where it was. */
        default void onServerDied(int posMs) { onError(); }
    }

    private static final String TAG = "Engine";
    private static final AudioAttributes ATTRS = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private static final int FADE_IN_MS = 150, FADE_OUT_MS = 100, TICK_MS = 16, WATCH_MS = 100;
    /** Slow MediaPlayer work, in order: release, open and prepare. No Looper, so player events go to the main thread. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "engine-io");
        t.setDaemon(true);
        return t;
    });

    /** One MediaPlayer plus its own volume ramp. */
    private static final class Track {
        final MediaPlayer mp;
        Song song;
        float gain = 1f, from, to = 1f, speed = 1f;
        float rg = 1f;        // ReplayGain factor of rgSong
        Song rgSong;
        long t0;
        int dur;
        boolean equalPower;   // crossfade curve (sin/cos) instead of linear
        Runnable done;
        /** Slow calls on mp still running on IO; the main thread must not call mp meanwhile (it would wait). */
        int io;
        boolean fresh;        // opened in the background and never started yet
        int lastPos, durMs;
        long lastAt;
        volatile long aheadUs = -1;   // how far mp's position is ahead of its sound; -1 = not measured yet

        Track(MediaPlayer mp) { this.mp = mp; }

        void ramp(float target, int ms, boolean eqPower, Runnable then) {
            from = gain; to = target; t0 = SystemClock.uptimeMillis(); dur = Math.max(1, ms);
            equalPower = eqPower; done = then;
        }

        boolean ramping() { return gain != to || done != null; }

        /** Advances the ramp; returns true when it has just finished. */
        boolean step(long now) {
            if (gain == to && done == null) return false;
            float t = Math.min(1f, (now - t0) / (float) dur);
            if (equalPower) {
                double a = t * Math.PI / 2;
                gain = (float) (to > from ? from + (to - from) * Math.sin(a) : to + (from - to) * Math.cos(a));
            } else {
                gain = from + (to - from) * t;
            }
            if (t >= 1f) { gain = to; return true; }
            return false;
        }
    }

    private final Context ctx;
    private final Callback cb;
    private final int session;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Track cur, next, fading;
    private boolean nextReady, nextChained, looping, wantPlay;
    /** Bumped to cancel a background open of the current (load) or next (setNext) song. */
    private int loadGen, nextGen;
    private Song nextLoading;
    private float base = 1f, master = 1f;
    /** Final speed = (user speed, or 1 while listening together) x small sync factor. Set in one place. */
    private float userSpeed = 1f, syncSpeed = 1f, speed = 1f;
    private int crossfadeMs;
    private boolean gapless = true;

    Engine(Context ctx, Callback cb, int sessionId) { this.ctx = ctx; this.cb = cb; this.session = sessionId; }

    int sessionId() { return session; }

    /** While phones listen together, every call goes to this exact player instead of MediaPlayer. */
    private PcmEngine pcm;

    /** Turns the exact player on or off, keeping the song, the position and play/pause. */
    void setExact(boolean on, boolean play) {
        if (on == exact()) return;
        if (on && returning) {                // still playing through the exact player
            returning = false;
            pcm.atEnd = null;
            dropNext();
            return;
        }
        Song s = song();
        int pos = position();
        if (on) {
            Track old = play && wantPlay && cur != null && !cur.fresh ? cur : null;
            if (old != null) {                // keep it playing until the exact player is ready
                dropNext();
                cur = null;
            }
            release();
            pcm = new PcmEngine(ctx, cb, session);
            pcm.setVolume(base);
            pcm.setMaster(master);
            leaving = old;
            if (old != null) {
                IO.execute(() -> old.aheadUs = PcmEngine.countedSilenceUs(ctx, old.song));
                handOver(HANDOVER_MS);
            }
            else if (s != null && pcm.loadAt(s, pos, 0) && play) pcm.start(false);
        } else {
            if (play && leaving != null) {    // the normal player never stopped
                Track t = leaving;
                leaving = null;
                h.removeCallbacks(handOverTick);
                h.removeCallbacks(blend);
                dropExact();
                cur = t;
                wantPlay = true;
                cur.ramp(1f, BLEND_MS, false, null);
                kick();
                applySpeed(cur);
                cb.onClockChanged();
            } else if (play && pcm.isPlaying() && userSpeed == 1f) {
                returning = true;
                pcm.atEnd = this::nearEnd;
                pcm.setNext(null);
                pcm.setSyncSpeed(syncSpeed = 1f);
                pcm.releaseAt(System.nanoTime());     // do not wait for listeners any more
            } else reopen(play);
        }
    }

    // ---- Back to the normal player ----

    // A switch in the middle of a song can be heard. After a Huddle the exact player finishes its song,
    // and the normal player starts the next one. Opening another song or changing the speed ends this too.
    private static final int START_MS = 130;      // MediaPlayer needs about this long from start to sound
    private boolean returning;

    private boolean nearEnd(long leftMs) {
        if (!returning || next == null || !nextReady || leftMs > START_MS + 60) return false;
        h.postDelayed(startNext, Math.max(0, leftMs - START_MS));
        return true;
    }

    private final Runnable startNext = this::startNextSong;

    private void startNextSong() {
        if (pcm == null) return;
        // A pause, a jump or a new Huddle came in between: the exact player watches the end again.
        if (!returning || next == null || !nextReady || !pcm.isPlaying() || pcm.leftMs() > START_MS + 60) { pcm.watch(); return; }
        PcmEngine p = pcm;
        long end = System.nanoTime() + p.leftMs() * 1_000_000L;
        pcm = null;
        returning = false;
        p.finish();
        cur = next;
        next = null;
        nextReady = false;
        wantPlay = true;
        cur.mp.setLooping(looping);
        try { cur.mp.start(); } catch (IllegalStateException e) { Log.w(TAG, "next start", e); }
        speed = userSpeed;
        applySpeed(cur);
        Track t = cur;
        h.postDelayed(() -> {
            long now = System.nanoTime(), at = t == cur && t.io == 0 ? mediaTimeUs(t, now) : -1;
            if (at > 0) Log.i(TAG, "normal player is back, " + ((now - end) / 1000 - at) / 1000 + " ms after the last song");
        }, 700);
        if (looping) cb.onClockChanged(); else cb.onCompleted(cur.song);
        watch();
    }

    private void dropExact() {
        endHandOver();
        PcmEngine p = pcm;
        pcm = null;
        returning = false;
        p.release();
        // The user may have changed the solo speed while the group played at 1x.
        syncSpeed = 1f;
        speed = userSpeed;
    }

    /** Opens the same song at the same place in the normal player. */
    private void reopen(boolean play) {
        Song s = song(), then = next != null ? next.song : nextLoading;
        int pos = position();
        dropExact();
        if (s == null || !load(s)) return;
        if (pos > 0) seekExact(pos);
        if (play) start(false);
        setNext(then);
    }

    // ---- Hand-over to the exact player ----

    // Opening a song takes long enough to hear. The normal player goes on while the exact player opens
    // the song a little ahead. Both then play the same sound for a moment, and the volume moves across.
    private static final int HANDOVER_MS = 1000, HANDOVER_MAX_MS = 4000, BLEND_MS = 60;
    private Track leaving;                // the normal player, heard until the hand-over ends
    private int handOverMs, handOverTo;   // time allowed, and the song position where the exact player starts

    private void handOver(int leadMs) {
        Track t = leaving;
        int pos = position();
        handOverMs = leadMs;
        handOverTo = pos + (int) (leadMs * t.speed);
        if (leadMs > HANDOVER_MAX_MS || handOverTo > duration(t) - 1000) {   // too slow, or the song is about to end
            endHandOver();
            if (pcm.loadAt(t.song, pos, 0)) pcm.start(false);
            return;
        }
        if (!pcm.loadAt(t.song, handOverTo, Long.MAX_VALUE)) { endHandOver(); return; }
        pcm.startSilent();
        h.post(handOverTick);
    }

    private final Runnable handOverTick = new Runnable() {
        @Override public void run() {
            Track t = leaving;
            if (t == null) return;
            long now = System.nanoTime(), at = t.io > 0 ? -1 : mediaTimeUs(t, now);
            if (at < 0) at = position() * 1000L;
            at -= Math.max(0, t.aheadUs);
            long left = (long) ((handOverTo * 1000L - at) / t.speed);      // µs until the normal player is there
            if (left < 40_000) { handOver(handOverMs * 2); return; }
            if (t.io > 0 || t.aheadUs < 0 || !pcm.primed()) { h.postDelayed(this, TICK_MS); return; }
            pcm.releaseAt(now + left * 1000);
            Log.i(TAG, "hand-over in " + left / 1000 + " ms");
            h.postDelayed(blend, left / 1000 + 150);
        }
    };

    private final Runnable blend = () -> {
        Track t = leaving;
        if (t == null) return;
        long now = System.nanoTime(), at = mediaTimeUs(t, now);
        long off = at < 0 ? 0 : (pcm.mediaTimeUs(now) - at + t.aheadUs) / 1000;
        Log.i(TAG, "hand-over off by " + off + " ms, counted silence " + t.aheadUs / 1000 + " ms");
        // A busy phone can hold up the exact player just after its start. Nobody hears it yet, so try again.
        if (Math.abs(off) > 20 && handOverMs < HANDOVER_MAX_MS) { handOver(handOverMs * 2); return; }
        pcm.fadeIn(BLEND_MS);
        t.ramp(0f, BLEND_MS, false, this::endHandOver);
        kick();
    };

    /** The normal player ended or failed: the exact player goes on at once. */
    private void cutOver() {
        endHandOver();
        pcm.releaseAt(System.nanoTime());
    }

    /** Drops the normal player. Every command that moves, stops or replaces the music calls this first. */
    private void endHandOver() {
        Track t = leaving;
        if (t == null) return;
        leaving = null;
        h.removeCallbacks(handOverTick);
        h.removeCallbacks(blend);
        releaseLater(t.mp);
        pcm.fullVolume();
        cb.onClockChanged();
    }

    boolean startAt(int position, long timeNs) {
        endHandOver();
        if (pcm == null || !pcm.seekAt(position, timeNs)) return false;
        if (!pcm.isPlaying()) pcm.start(false);
        return true;
    }

    int speakerLeadMs() { return pcm == null ? 0 : pcm.speakerLeadMs(); }
    android.media.AudioDeviceInfo speakerOutput() { return pcm == null ? null : pcm.speakerOutput(); }
    boolean primed() { return pcm != null && pcm.primed(); }
    boolean releaseAt(long timeNs) { return pcm != null && pcm.releaseAt(timeNs); }

    boolean exact() { return pcm != null && !returning; }

    // Huddle follows the host's normal clock, regardless of the saved solo speed.
    float sessionSpeed() {
        if (leaving != null) return leaving.speed;
        if (pcm != null) return pcm.clockRunning() ? 1f : 0f;
        return cur == null ? 0f : cur.speed;
    }

    /** Opens a song (paused) on the calling thread; blocks for tens of ms. Returns false if it cannot be played. */
    boolean load(Song s) {
        endHandOver();
        if (returning) dropExact();
        if (pcm != null) return pcm.load(s);
        release();
        MediaPlayer mp = create();
        try {
            mp.setDataSource(ctx, s.uri());
            mp.prepare();
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + s.path + ": " + e);
            mp.release();
            return false;
        }
        cur = new Track(mp);
        cur.song = s;
        mp.setLooping(looping);
        applyVolume(cur);
        return true;
    }

    /**
     * Opens a song (paused) in the background. The old players stop at once. done runs on the main
     * thread: true = ready (hasSong), false = it cannot be played. A later load or release cancels it
     * (done is then never called). A next song that is already prepared starts from there.
     */
    void loadAsync(Song s, Consumer<Boolean> done) {
        endHandOver();
        if (returning) dropExact();
        if (pcm != null) { pcm.loadAsync(s, done); return; }
        Track ready = null;
        final boolean chained = nextChained;
        if (cur != null && nextReady && next.song == s && !looping) {
            ready = next;
            next = null;
            nextReady = false;
            nextChained = false;
        }
        // Closing a player is slow: silence the old one now, and close it after the new song has started.
        final MediaPlayer old = cur == null ? null : cur.mp;
        cur = null;
        release();
        final int gen = loadGen;
        if (old != null) {
            final boolean unchain = ready != null && chained;
            IO.execute(() -> {
                try { old.setVolume(0f, 0f); } catch (Exception ignored) { }
                try { if (unchain) old.setNextMediaPlayer(null); } catch (Exception ignored) { }
            });
        }
        if (ready != null) {
            cur = ready;
            cur.fresh = true;
            h.post(() -> {
                if (gen == loadGen) done.accept(true);
                releaseLater(old);
            });
            return;
        }
        IO.execute(() -> {
            MediaPlayer mp = create();
            boolean ok = true;
            int d = 0;
            try {
                mp.setDataSource(ctx, s.uri());
                mp.prepare();
                d = mp.getDuration();
            } catch (Exception e) {
                Log.w(TAG, "cannot open " + s.path + ": " + e);
                ok = false;
            }
            final boolean fine = ok;
            final int durMs = Math.max(0, d);
            h.post(() -> {
                if (gen != loadGen) { releaseLater(old); releaseLater(mp); return; }
                if (!fine) { releaseLater(old); releaseLater(mp); done.accept(false); return; }
                cur = new Track(mp);
                cur.song = s;
                cur.durMs = durMs;
                cur.fresh = true;
                mp.setLooping(looping);
                applyVolume(cur);
                done.accept(true);
                releaseLater(old);
            });
        });
    }

    /** Releases a player on the worker thread (release blocks); silences it first so it stops at once. */
    private static void releaseLater(MediaPlayer mp) {
        if (mp == null) return;
        IO.execute(() -> {
            try { mp.setVolume(0f, 0f); } catch (Exception ignored) { }
            try { mp.release(); } catch (Exception ignored) { }
        });
    }

    /** Prepares the song that follows, or clears it when s is null. Opening the file runs in the background. */
    void setNext(Song s) {
        if (pcm != null && !returning) { pcm.setNext(s); return; }
        if (returning && looping) s = pcm.song();      // the normal player repeats it from its next start
        if (cur == null && !returning) return;
        openNext(s);
    }

    private void openNext(Song s) {
        if (s != null && next != null && s == next.song && !looping) {
            chainIfReady();
            return;
        }
        if (s != null && s == nextLoading && next == null && !looping) return;  // already on its way
        dropNext();
        if (s == null || looping && !returning) return;
        final int gen = nextGen;
        nextLoading = s;
        IO.execute(() -> {
            MediaPlayer mp = create();
            boolean ok = true;
            try {
                mp.setDataSource(ctx, s.uri());
            } catch (Exception e) {
                Log.w(TAG, "cannot open next " + s.path + ": " + e);
                ok = false;
            }
            final boolean fine = ok;
            h.post(() -> {
                if (gen != nextGen || cur == null && !returning || !fine) {
                    if (gen == nextGen) nextLoading = null;
                    releaseLater(mp);
                    return;
                }
                nextLoading = null;
                Track t = new Track(mp);
                t.song = s;
                next = t;
                applyVolume(t);                   // full volume for a gapless hand-over; crossfade resets it
                mp.setOnPreparedListener(p -> {
                    if (next != t || cur == null && !returning) return;
                    nextReady = true;
                    chainIfReady();
                    watch();
                });
                try {
                    mp.prepareAsync();
                } catch (Exception e) {
                    Log.w(TAG, "cannot prepare next " + s.path + ": " + e);
                    dropNext();
                }
            });
        });
    }

    /** Gapless chain only when crossfade is off and gapless is on. */
    private void chainIfReady() {
        if (cur == null || next == null || !nextReady) return;
        boolean want = cb.syncActive() || (crossfadeMs == 0 && gapless);
        if (want == nextChained) return;
        nextChained = want;
        // setNextMediaPlayer blocks for 50-120 ms (the system readies the next player), so not here.
        final Track ct = cur;
        final MediaPlayer a = cur.mp, b = want ? next.mp : null;
        ct.io++;
        IO.execute(() -> {
            boolean ok = true;
            try {
                a.setNextMediaPlayer(b);
            } catch (Exception e) {
                Log.w(TAG, "setNextMediaPlayer failed", e);
                ok = false;
            }
            final boolean fine = ok;
            h.post(() -> {
                ct.io--;
                if (!fine && cur == ct && next != null && b == next.mp) nextChained = false;
            });
        });
    }

    private void dropNext() { dropNext(true); }

    /** unchain = false when the current player is dropped too (no need to undo the chain first). */
    private void dropNext(boolean unchain) {
        nextGen++;
        nextLoading = null;
        if (unchain && cur != null && nextChained) {
            final Track ct = cur;
            final MediaPlayer a = cur.mp;
            ct.io++;
            IO.execute(() -> {
                try { a.setNextMediaPlayer(null); } catch (Exception ignored) { }
                h.post(() -> ct.io--);
            });
        }
        if (next != null) releaseLater(next.mp);
        next = null;
        nextReady = false;
        nextChained = false;
    }

    private void dropFading() {
        if (fading == null) return;
        releaseLater(fading.mp);
        fading = null;
    }

    /** Stops and drops all players (released in the background) and cancels a background open. */
    void release() {
        endHandOver();
        if (returning) dropExact();
        if (pcm != null) { pcm.release(); return; }
        loadGen++;
        dropNext(false);
        dropFading();
        if (cur != null) releaseLater(cur.mp);
        cur = null;
        wantPlay = false;
        h.removeCallbacks(tick);
        h.removeCallbacks(watcher);
    }

    boolean hasSong() { return pcm != null ? pcm.hasSong() : cur != null; }
    Song song() { return pcm != null ? pcm.song() : cur == null ? null : cur.song; }
    boolean isPlaying() { return pcm != null ? pcm.isPlaying() : cur != null && wantPlay; }
    /** Position in ms. While a slow call on the player runs in the background, an estimate (never waits). */
    int position() {
        if (leaving == null && pcm != null) return pcm.position();
        Track t = leaving != null ? leaving : cur;
        if (t == null) return 0;
        long now = SystemClock.uptimeMillis();
        if (t.io > 0) return t.lastPos + (wantPlay || t == leaving ? (int) ((now - t.lastAt) * speed) : 0);
        try {
            t.lastPos = t.mp.getCurrentPosition();
            t.lastAt = now;
            return t.lastPos;
        } catch (IllegalStateException e) { return 0; }
    }
    int duration() {
        return pcm != null ? pcm.duration() : duration(cur);
    }

    private static int duration(Track t) {
        if (t == null) return 0;
        if (t.durMs > 0 || t.io > 0) return t.durMs;
        try { return t.durMs = Math.max(0, t.mp.getDuration()); } catch (IllegalStateException e) { return 0; }
    }

    /** Starts playing; fade = short volume ramp up from silence. */
    void start(boolean fade) {
        if (leaving != null) return;      // already playing, and the exact player follows
        if (pcm != null) { pcm.start(fade); return; }
        if (cur == null) return;
        wantPlay = true;
        // First start of a song opened in the background, or a pause still queued there: start on IO
        // too, after that work, so a late pause can never win over this start.
        boolean queued = cur.fresh || cur.io > 0;
        boolean wasRunning = !queued && cur.mp.isPlaying();
        if (fade) {
            if (!wasRunning) { cur.gain = 0f; applyVolume(cur); }
            cur.ramp(1f, FADE_IN_MS, false, null);
        } else {
            cur.gain = 1f; cur.to = 1f; cur.done = null;
            applyVolume(cur);
        }
        if (queued) {
            final Track t = cur;
            t.fresh = false;
            t.lastAt = SystemClock.uptimeMillis();
            t.io++;
            IO.execute(() -> {
                try { if (!t.mp.isPlaying()) t.mp.start(); } catch (IllegalStateException e) { Log.w(TAG, "start failed", e); }
                h.post(() -> {
                    t.io--;
                    if (t != cur || !wantPlay) return;
                    applySpeed(t);
                    cb.onClockChanged();
                });
            });
        } else if (!wasRunning) {
            try { cur.mp.start(); } catch (IllegalStateException e) { Log.w(TAG, "start failed", e); }
        }
        if (cur.io == 0) applySpeed(cur);
        if (fading != null && !fading.mp.isPlaying()) {
            try { fading.mp.start(); } catch (IllegalStateException ignored) { dropFading(); }
        }
        kick();
        watch();
    }

    /** Pauses; fade = short volume ramp down first. */
    void pause(boolean fade) {
        if (leaving != null) {            // stop where the music is now, not where the exact player waits
            int pos = position();
            endHandOver();
            pcm.pause(false);
            pcm.seekExact(pos);
            return;
        }
        if (pcm != null) { pcm.pause(fade); return; }
        if (cur == null) return;
        wantPlay = false;
        h.removeCallbacks(watcher);
        dropFading();                     // a running crossfade ends at once on pause
        if (cur.io > 0) {                 // a background start may still be running: pause after it, in order
            final Track t = cur;
            t.io++;                       // counted, so a quick play after this queues behind it
            IO.execute(() -> {
                try { if (t.mp.isPlaying()) t.mp.pause(); } catch (IllegalStateException ignored) { }
                h.post(() -> {
                    t.io--;
                    if (t == cur && !wantPlay) cb.onClockChanged();
                });
            });
            return;
        }
        if (!cur.mp.isPlaying()) { cur.ramp(cur.gain, 1, false, null); return; }
        if (fade) {
            Track t = cur;
            t.ramp(0f, FADE_OUT_MS, false, () -> {
                if (t == cur && !wantPlay) {
                    try { t.mp.pause(); } catch (IllegalStateException ignored) { }
                    cb.onClockChanged();
                }
            });
            kick();
        } else {
            try { cur.mp.pause(); } catch (IllegalStateException ignored) { }
        }
    }

    void seekTo(int ms) {
        endHandOver();
        if (pcm != null) { pcm.seekTo(ms); return; }
        if (cur == null) return;
        dropFading();
        if (cur.gain < 1f && wantPlay && cur.done == null) { cur.ramp(1f, FADE_IN_MS, false, null); kick(); }
        cur.lastPos = ms;
        cur.lastAt = SystemClock.uptimeMillis();
        try { cur.mp.seekTo(ms, MediaPlayer.SEEK_PREVIOUS_SYNC); } catch (IllegalStateException ignored) { }
    }

    void setLooping(boolean on) {
        if (pcm != null) { looping = on; return; }
        looping = on;
        if (cur != null) cur.mp.setLooping(on);
        if (on) dropNext();
        watch();
    }

    /** Base volume: 0 in silent test mode, lower when ducked. */
    void setVolume(float v) { base = v; if (pcm != null) pcm.setVolume(v); applyAll(); }

    /** Reads the ReplayGain factor of every open song again (after a setting change or a late tag read). */
    void refreshGains() {
        if (pcm != null) pcm.refreshGains();
        for (Track t : new Track[] {cur, next, fading, leaving}) if (t != null) t.rgSong = null;
        applyAll();
    }

    /** The track's ReplayGain factor, asked once per song (and again after refreshGains). */
    private float rg(Track t) {
        if (t.song == null) return 1f;
        if (t.rgSong != t.song) { t.rgSong = t.song; t.rg = cb.songGain(t.song); }
        return t.rg;
    }

    /** Extra volume factor, used by the sleep timer fade. */
    void setMaster(float v) { master = Math.max(0f, Math.min(1f, v)); if (pcm != null) pcm.setMaster(master); applyAll(); }

    void setCrossfade(int ms) {
        crossfadeMs = Math.max(0, ms);
        chainIfReady();
        watch();
    }

    void setGapless(boolean on) { gapless = on; chainIfReady(); }

    /** The user's speed setting (Prefs.SPEED). */
    void setUserSpeed(float s) { userSpeed = Math.max(0.5f, Math.min(2f, s)); updateSpeed(); }

    /** Small change (about 0.97 - 1.03) to stay in time with other phones. */
    void setSyncSpeed(float s) { syncSpeed = s; updateSpeed(); }

    private void updateSpeed() {
        if (returning && userSpeed != 1f) { reopen(pcm.isPlaying()); return; }
        if (pcm != null) { pcm.setSyncSpeed(syncSpeed); return; }
        speed = (cb.syncActive() ? 1f : userSpeed) * syncSpeed;
        if (cur != null && wantPlay) applySpeed(cur);
        if (fading != null) applySpeed(fading);
        watch();
    }

    private void applySpeed(Track t) {
        if (Math.abs(t.speed - speed) < 0.0005f) return;
        try {
            if (!t.mp.isPlaying()) return;           // setting params on a paused player would start it
            t.mp.setPlaybackParams(new PlaybackParams().setSpeed(speed).setPitch(1f));
            t.speed = speed;
        } catch (Exception e) { Log.w(TAG, "speed " + speed + " failed", e); }
    }

    /** Playback time at the specified System.nanoTime, or -1 when unavailable. */
    long mediaTimeUs(long now) {
        if (leaving == null && pcm != null) return pcm.mediaTimeUs(now);
        return mediaTimeUs(leaving != null ? leaving : cur, now);
    }

    private static long mediaTimeUs(Track t, long now) {
        try {
            MediaTimestamp ts = t == null ? null : t.mp.getTimestamp();
            if (ts == null || ts.getMediaClockRate() <= 0f) return -1;
            long anchor = android.os.Build.VERSION.SDK_INT >= 29 ? ts.getAnchorSystemNanoTime() : ts.getAnchorSytemNanoTime();
            return ts.getAnchorMediaTimeUs() + (long) ((now - anchor) / 1000 * ts.getMediaClockRate());
        } catch (Exception e) { return -1; }
    }

    /** Seeks to the exact position, not the nearest key frame. */
    void seekExact(int ms) {
        endHandOver();
        if (pcm != null) { pcm.seekExact(ms); return; }
        if (cur == null) return;
        dropFading();
        cur.lastPos = ms;
        cur.lastAt = SystemClock.uptimeMillis();
        try { cur.mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST); } catch (IllegalStateException ignored) { }
    }

    private void applyAll() {
        if (cur != null) applyVolume(cur);
        if (next != null) applyVolume(next);
        if (fading != null) applyVolume(fading);
        if (leaving != null) applyVolume(leaving);
    }

    private void applyVolume(Track t) {
        float v = base * master * t.gain * rg(t);
        try { t.mp.setVolume(v, v); } catch (IllegalStateException ignored) { }
    }

    private MediaPlayer create() {
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioAttributes(ATTRS);
        try { mp.setAudioSessionId(session); } catch (Exception e) { Log.w(TAG, "session id", e); }
        mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setOnCompletionListener(this);
        mp.setOnSeekCompleteListener(p -> {
            if (cur == null || p != cur.mp) return;
            watch();
            cb.onClockChanged();
        });
        mp.setOnErrorListener(this);
        mp.setVolume(0f, 0f);
        return mp;
    }

    // ---- Volume ramps ----

    private void kick() { h.removeCallbacks(tick); h.post(tick); }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            boolean more = false;
            for (Track t : new Track[] {cur, fading, leaving}) {
                if (t == null) continue;
                boolean finished = t.step(now);
                applyVolume(t);
                if (finished && t.done != null) { Runnable d = t.done; t.done = null; d.run(); }
                else if (!finished && t.ramping()) more = true;
            }
            if (more) h.postDelayed(this, TICK_MS);
        }
    };

    // ---- Crossfade watcher ----

    private void watch() {
        h.removeCallbacks(watcher);
        if (crossfadeMs > 0 && cur != null && nextReady && wantPlay && !looping && !cb.syncActive()) h.postDelayed(watcher, WATCH_MS);
    }

    private final Runnable watcher = new Runnable() {
        @Override public void run() {
            if (crossfadeMs <= 0 || cur == null || !wantPlay || looping || cb.syncActive()) return;
            if (next == null || !nextReady) return;
            int delay = WATCH_MS;
            if (fading == null) {
                int dur = duration(), pos = position();
                int fadeMs = Math.min(crossfadeMs, Math.max(1000, dur / 3));
                int left = (int) ((dur - pos) / speed);
                if (dur > 0 && left <= fadeMs) { beginCrossfade(Math.max(300, left)); return; }
                // Check closely only near the fade. Seeks and speed changes reset this timer.
                if (dur > 0) delay = Math.max(WATCH_MS, Math.min(15_000, left - fadeMs - 500));
            }
            h.postDelayed(this, delay);
        }
    };

    private void beginCrossfade(int ms) {
        Log.i(TAG, "crossfade " + ms + " ms");
        dropFading();
        fading = cur;
        Track old = fading;
        old.ramp(0f, ms, true, () -> { if (fading == old) dropFading(); });
        cur = next;
        next = null;
        nextReady = false;
        nextChained = false;
        cur.gain = 0f;
        cur.ramp(1f, ms, true, null);
        cur.mp.setLooping(looping);
        applyVolume(cur);
        try { cur.mp.start(); } catch (IllegalStateException e) { Log.w(TAG, "crossfade start", e); }
        applySpeed(cur);
        kick();
        cb.onCompleted(cur.song);
        watch();
    }

    // ---- MediaPlayer events ----

    @Override public void onCompletion(MediaPlayer mp) {
        if (fading != null && mp == fading.mp) { dropFading(); return; }
        if (leaving != null && mp == leaving.mp) { cutOver(); return; }
        if (cur == null || mp != cur.mp) return;
        if (nextChained && next != null) {             // gapless: next already running
            Track old = cur;
            cur = next;
            next = null;
            nextReady = false;
            nextChained = false;
            cur.gain = old.gain;
            applyVolume(cur);
            // The chain is set in the background; if the song ended before that, start the next one here.
            if (wantPlay) {
                try { if (!cur.mp.isPlaying()) cur.mp.start(); } catch (IllegalStateException e) { Log.w(TAG, "next start", e); }
            }
            releaseLater(old.mp);
            applySpeed(cur);
            cb.onCompleted(cur.song);
            watch();
        } else if (crossfadeMs > 0 && next != null && nextReady && !cb.syncActive()) {
            beginCrossfade(300);                       // too short to fade in time; quick blend
        } else {
            wantPlay = false;
            cb.onCompleted(null);
        }
    }

    @Override public boolean onError(MediaPlayer mp, int what, int extra) {
        Log.w(TAG, "error " + what + "/" + extra);
        if (next != null && mp == next.mp) { dropNext(); return true; }
        if (fading != null && mp == fading.mp) { dropFading(); return true; }
        if (leaving != null && mp == leaving.mp) { cutOver(); return true; }
        if (cur != null && mp == cur.mp) {
            Track t = cur;
            // The dead player cannot be asked: estimate from the last position read.
            long pos = t.lastAt == 0 ? 0 : t.lastPos + (wantPlay ? (long) ((SystemClock.uptimeMillis() - t.lastAt) * speed) : 0);
            if (t.durMs > 0) pos = Math.min(pos, Math.max(0, t.durMs - 500));
            release();
            if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED) cb.onServerDied((int) pos);   // the song is fine: open it again
            else cb.onError();
        }
        return true;
    }
}
