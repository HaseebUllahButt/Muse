package dev.player.playback;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.PlaybackParams;
import android.os.PowerManager;
import android.util.Log;

import dev.player.library.Song;

/** Two MediaPlayers: the current one and the next one, chained for gapless playback. */
final class Engine implements MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {
    interface Callback {
        /** Current song finished. switched = the next player already took over seamlessly. */
        void onCompleted(Song switchedTo);
        /** The current player failed. */
        void onError();
    }

    private static final String TAG = "Engine";
    private static final AudioAttributes ATTRS = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();

    private final Context ctx;
    private final Callback cb;
    private MediaPlayer cur, next;
    private Song curSong, nextSong;
    private boolean nextReady, looping;
    private float volume = 1f;

    Engine(Context ctx, Callback cb) { this.ctx = ctx; this.cb = cb; }

    /** Opens a song (paused). Returns false if it cannot be played. */
    boolean load(Song s) {
        release();
        MediaPlayer mp = create();
        try {
            mp.setDataSource(ctx, s.uri());
            mp.prepare();
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + s.path, e);
            mp.release();
            return false;
        }
        cur = mp;
        curSong = s;
        cur.setLooping(looping);
        return true;
    }

    /** Prepares the song that follows, or clears it when s is null. */
    void setNext(Song s) {
        if (cur == null) return;
        if (s != null && s == nextSong && next != null && !looping) return;
        dropNext();
        if (s == null || looping) return;
        MediaPlayer mp = create();
        next = mp;
        nextSong = s;
        mp.setOnPreparedListener(p -> {
            if (p != next || cur == null) return;
            try { cur.setNextMediaPlayer(p); nextReady = true; }
            catch (Exception e) { Log.w(TAG, "setNextMediaPlayer failed", e); }
        });
        try {
            mp.setDataSource(ctx, s.uri());
            mp.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "cannot open next " + s.path, e);
            dropNext();
        }
    }

    private void dropNext() {
        if (cur != null && nextReady) {
            try { cur.setNextMediaPlayer(null); } catch (Exception ignored) { }
        }
        if (next != null) next.release();
        next = null;
        nextSong = null;
        nextReady = false;
    }

    void release() {
        dropNext();
        if (cur != null) cur.release();
        cur = null;
        curSong = null;
    }

    boolean hasSong() { return cur != null; }
    Song song() { return curSong; }
    void start() { if (cur != null) cur.start(); }
    void pause() { if (cur != null && cur.isPlaying()) cur.pause(); }
    boolean isPlaying() { return cur != null && cur.isPlaying(); }
    int position() { return cur == null ? 0 : cur.getCurrentPosition(); }
    int duration() { return cur == null ? 0 : cur.getDuration(); }
    void seekTo(int ms) { if (cur != null) cur.seekTo(ms, MediaPlayer.SEEK_PREVIOUS_SYNC); }

    // ---- Listen-together (Huddle) helpers ----

    private float speed = 1f;

    /** Exact media time anchored to System.nanoTime, or null. */
    MediaTimestamp timestamp() {
        try { return cur == null ? null : cur.getTimestamp(); } catch (Exception e) { return null; }
    }

    /** Seeks to the exact position, not the nearest key frame. */
    void seekExact(int ms) { if (cur != null) cur.seekTo(ms, MediaPlayer.SEEK_CLOSEST); }

    /** Small speed change to catch up or fall back. Only acts while playing: on a paused
     *  MediaPlayer a speed change starts playback. */
    void setSpeed(float s) {
        if (cur == null || !cur.isPlaying()) return;
        if (Math.abs(s - speed) < 0.0005f && Math.abs(currentSpeed() - s) < 0.0005f) return;
        try {
            cur.setPlaybackParams(new PlaybackParams().setSpeed(s).setPitch(1f));
            speed = s;
        } catch (Exception e) { Log.w(TAG, "speed " + s + " failed", e); }
    }

    private float currentSpeed() {
        try { return cur.getPlaybackParams().getSpeed(); } catch (Exception e) { return 1f; }
    }

    void setLooping(boolean on) {
        looping = on;
        if (cur != null) cur.setLooping(on);
        if (on) dropNext();
    }

    void setVolume(float v) {
        volume = v;
        if (cur != null) cur.setVolume(v, v);
        if (next != null) next.setVolume(v, v);
    }

    private MediaPlayer create() {
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioAttributes(ATTRS);
        mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        mp.setVolume(volume, volume);
        return mp;
    }

    @Override public void onCompletion(MediaPlayer mp) {
        if (mp != cur) return;
        if (nextReady && next != null) {
            MediaPlayer old = cur;
            cur = next;
            curSong = nextSong;
            next = null;
            nextSong = null;
            nextReady = false;
            old.release();
            cb.onCompleted(curSong);
        } else {
            cb.onCompleted(null);
        }
    }

    @Override public boolean onError(MediaPlayer mp, int what, int extra) {
        Log.w(TAG, "error " + what + "/" + extra);
        if (mp == next) { dropNext(); return true; }
        if (mp == cur) { release(); cb.onError(); }
        return true;
    }
}
