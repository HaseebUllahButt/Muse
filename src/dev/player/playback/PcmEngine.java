package dev.player.playback;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import dev.player.library.Song;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.function.Consumer;

/**
 * Exact player for listening together. It decodes the song itself and feeds the speaker directly, so it
 * knows which sample is heard at which moment (AudioTrack timestamps), to well under a millisecond.
 * Small timing fixes stretch the sound by a fraction of a percent: no audible jumps.
 *
 * Same calls as {@link Engine}; Engine hands every call to this class while phones listen together.
 * Main thread only, except the feeder thread inside.
 */
final class PcmEngine {
    private static final String TAG = "PcmEngine";
    private static final int FADE_IN_MS = 300, FADE_OUT_MS = 180, WATCH_MS = 50;

    private final Context ctx;
    private final Engine.Callback cb;
    private final int session;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final PowerManager.WakeLock wake;

    // ---- Main-thread state ----
    private Song cur;               // the song heard now
    private Song nextSong;          // follows cur without a gap
    private boolean wantPlay;
    private float base = 1f, master = 1f, gain = 1f, rgVal = 1f;
    private Song rgSong;
    private int durMs;
    private Feeder feeder;
    private int loadGen;
    /** Asked with the ms left while the end of the last song plays. True = the caller goes on from there. */
    java.util.function.LongPredicate atEnd;

    PcmEngine(Context ctx, Engine.Callback cb, int session) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
        this.session = session;
        PowerManager pm = this.ctx.getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "player:huddle-pcm");
        wake.setReferenceCounted(false);
    }

    // ---- Engine calls ----

    boolean load(Song s) { return loadAt(s, 0, 0); }

    /** Opens s at this position. A startNs of Long.MAX_VALUE warms up the speaker and waits for releaseAt. */
    boolean loadAt(Song s, int ms, long startNs) {
        release();
        Feeder f = Feeder.open(this, s, Math.max(0, ms) * 1000L);
        if (f == null) return false;
        f.startNs = startNs;
        if (startNs > 0) f.prefill();
        attach(f, s);
        return true;
    }

    void loadAsync(Song s, Consumer<Boolean> done) {
        release();
        final int gen = loadGen;
        new Thread(() -> {
            Feeder f = Feeder.open(this, s, 0);
            h.post(() -> {
                if (gen != loadGen) { if (f != null) f.quit(); return; }
                if (f == null) { done.accept(false); return; }
                attach(f, s);
                done.accept(true);
            });
        }, "pcm-open").start();
    }

    private void attach(Feeder f, Song s) {
        feeder = f;
        cur = s;
        durMs = f.durMs;
        f.next = nextSong;
        applyVolume();
        f.start();
    }

    void setNext(Song s) {
        nextSong = s;
        Feeder f = feeder;
        if (f != null) f.next = s;
    }

    void release() {
        loadGen++;
        Feeder f = feeder;
        feeder = null;
        cur = null;
        wantPlay = false;
        if (f != null) f.quit();
        h.removeCallbacks(watcher);
        h.removeCallbacks(ramp);
        if (wake.isHeld()) wake.release();
    }

    boolean hasSong() { return cur != null; }
    Song song() { return cur; }
    boolean isPlaying() { return cur != null && wantPlay; }
    boolean clockRunning() { return wantPlay && feeder != null && feeder.clockRunning; }
    int duration() { return durMs; }

    int position() {
        Feeder f = feeder;
        return f == null ? 0 : (int) (f.mediaUsAt(System.nanoTime()) / 1000);
    }

    long mediaTimeUs(long now) {
        Feeder f = feeder;
        return f == null ? -1 : f.mediaUsAt(now);
    }

    void start(boolean fade) {
        Feeder f = feeder;
        if (f == null) return;
        wantPlay = true;
        if (fade && !f.playing) { gain = 0f; rampTo(1f, FADE_IN_MS); } else { gain = 1f; target = 1f; }
        applyVolume();
        f.play();
        if (!wake.isHeld()) wake.acquire(6 * 60 * 60 * 1000L);
        watch();
    }

    /** Plays without sound until fadeIn or fullVolume. */
    void startSilent() {
        start(false);
        gain = target = 0f;
        applyVolume();
    }

    void fadeIn(int ms) { rampTo(1f, ms); }

    void fullVolume() {
        h.removeCallbacks(ramp);
        gain = target = 1f;
        applyVolume();
    }

    void pause(boolean fade) {
        Feeder f = feeder;
        if (f == null) return;
        wantPlay = false;
        if (fade && f.playing) {
            rampTo(0f, FADE_OUT_MS);
            h.postDelayed(() -> { if (!wantPlay && feeder == f) f.pause(); }, FADE_OUT_MS + 20);
        } else f.pause();
        if (wake.isHeld()) wake.release();
    }

    void seekTo(int ms) { seekExact(ms); }

    /** Exact jump: the feeder starts again at this sample. */
    void seekExact(int ms) { seekAt(ms, 0); }

    boolean seekAt(int ms, long startNs) {
        Feeder f = feeder;
        if (f == null) return false;
        // A newly loaded track already has an open decoder at zero. Start it
        // on the shared clock without opening the same file and decoder twice.
        if (ms == 0 && startNs > 0 && f.startUs == 0 && f.playNano == 0) {
            f.speed = 1f;
            f.startNs = startNs;
            if (f.written == 0) f.prefill();
            return true;
        }
        Feeder g = Feeder.open(this, cur, Math.max(0, ms) * 1000L);
        if (g == null) return false;
        g.next = nextSong;
        g.speed = startNs == 0 ? f.speed : 1f;
        g.startNs = startNs;
        if (startNs > 0) g.prefill();
        f.quit();
        feeder = g;
        applyVolume();
        g.start();
        if (wantPlay) g.play();
        return true;
    }

    int speakerLeadMs() { return feeder == null ? 0 : feeder.leadMs; }
    android.media.AudioDeviceInfo speakerOutput() {
        AudioTrack track = feeder == null ? null : feeder.at;
        return track == null ? null : track.getRoutedDevice();
    }
    boolean primed() { return feeder != null && feeder.warm; }

    boolean releaseAt(long timeNs) {
        Feeder f = feeder;
        if (f == null || f.startNs != Long.MAX_VALUE || !wantPlay) return false;
        f.startNs = timeNs;
        return true;
    }

    /** Time until the last sample is heard, or Long.MAX_VALUE while there is more to decode. */
    long leftMs() {
        Feeder f = feeder;
        return f == null || !f.ended ? Long.MAX_VALUE
                : Math.max(0, f.written - f.heardFrame(System.nanoTime())) * 1000 / f.rate;
    }

    /** Plays what is left in the speaker queue, then closes without telling anyone. */
    void finish() {
        long left = leftMs();
        h.removeCallbacks(watcher);
        h.postDelayed(this::release, Math.min(1000, left) + 50);
    }

    void setVolume(float v) { base = v; applyVolume(); }
    void setMaster(float v) { master = Math.max(0f, Math.min(1f, v)); applyVolume(); }
    void refreshGains() { rgSong = null; applyVolume(); }

    /** Small change (about 0.97 - 1.03) to stay in time with other phones. */
    void setSyncSpeed(float s) {
        Feeder f = feeder;
        if (f != null) f.speed = Math.max(0.9f, Math.min(1.1f, s));
    }

    /**
     * How far the position from MediaPlayer is ahead of the sound, in µs. MP3 and AAC files begin with silence
     * from the encoder. Android removes it but still counts it, up to 60 ms. Decodes the first few packets.
     */
    static long countedSilenceUs(Context ctx, Song s) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(ctx, s.uri(), null);
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount() && fmt == null; i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { fmt = ex.getTrackFormat(i); ex.selectTrack(i); }
            }
            if (fmt == null || audioChipPlays(fmt)) return 0;
            dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            dec.configure(fmt, null, null, 0);
            dec.start();
            int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            long frames = 0, end = System.nanoTime() + 1_000_000_000L;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            for (int packets = 0; System.nanoTime() < end; ) {
                int i = dec.dequeueInputBuffer(0);
                if (i >= 0) {
                    int n = ex.readSampleData(dec.getInputBuffer(i), 0);
                    if (n < 0) return 0;
                    dec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0);
                    ex.advance();
                }
                int o = dec.dequeueOutputBuffer(info, 5000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = dec.getOutputFormat().getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = dec.getOutputFormat().getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
                if (o < 0) continue;
                dec.releaseOutputBuffer(o, false);
                if (info.size == 0) continue;
                if (++packets == 4) {                 // the silence is gone by now
                    long ahead = info.presentationTimeUs - frames * 1_000_000L / rate;
                    return ahead > 0 && ahead < 200_000 ? ahead : 0;
                }
                frames += info.size / 2 / Math.max(1, ch);
            }
        } catch (Exception e) {
            Log.w(TAG, "start of " + s.path + ": " + e);
        } finally {
            if (dec != null) dec.release();
            ex.release();
        }
        return 0;
    }

    /** True when the phone's audio chip can decode this song for MediaPlayer. It counts only what it plays. */
    private static boolean audioChipPlays(MediaFormat fmt) {
        if (android.os.Build.VERSION.SDK_INT < 29) return false;
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        int encoding = MediaFormat.MIMETYPE_AUDIO_MPEG.equals(mime) ? AudioFormat.ENCODING_MP3
                : MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime) ? AudioFormat.ENCODING_AAC_LC : 0;
        if (encoding == 0) return false;
        return android.media.AudioManager.isOffloadedPlaybackSupported(new AudioFormat.Builder().setEncoding(encoding)
                .setSampleRate(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                .setChannelMask(fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1
                        ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO).build(),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
    }

    // ---- Volume ----

    private float target = 1f, rampFrom;
    private long rampStart;
    private int rampMs;
    private final Runnable ramp = new Runnable() {
        @Override public void run() {
            float t = Math.min(1f, (System.nanoTime() - rampStart) / 1e6f / Math.max(1, rampMs));
            gain = rampFrom + (target - rampFrom) * t;
            applyVolume();
            if (t < 1f) h.postDelayed(this, 16);
        }
    };

    private void rampTo(float to, int ms) {
        h.removeCallbacks(ramp);
        rampFrom = gain;
        target = to;
        rampMs = ms;
        rampStart = System.nanoTime();
        h.post(ramp);
    }

    private void applyVolume() {
        if (cur != null && rgSong != cur) { rgSong = cur; rgVal = cb.songGain(cur); }
        Feeder f = feeder;
        if (f != null) f.volume(base * master * gain * rgVal);
    }

    // ---- Song changes and ends ----

    private final Runnable watcher = new Runnable() {
        @Override public void run() {
            Feeder f = feeder;
            if (f == null) return;
            if (f.failed) { release(); cb.onError(); return; }
            if (!wantPlay) return;
            if (atEnd != null && f.ended && atEnd.test(leftMs())) return;
            Song heard = f.songAt(System.nanoTime());
            if (heard != null && heard != cur) {            // gapless change reached the speaker
                cur = heard;
                durMs = f.durOf(heard);
                nextSong = null;
                f.next = null;
                rgSong = null;
                applyVolume();
                cb.onCompleted(heard);
            } else if (f.drained()) {                       // end of the last song
                Song n = f.next;
                if (n != null) {                            // other format: a short gap, then go on
                    Feeder g = Feeder.open(PcmEngine.this, n, 0);
                    f.quit();
                    if (g == null) { feeder = null; cur = null; cb.onError(); return; }
                    feeder = g;
                    cur = n;
                    durMs = g.durMs;
                    nextSong = null;
                    rgSong = null;
                    applyVolume();
                    g.start();
                    if (wantPlay) g.play();
                    cb.onCompleted(n);
                } else {
                    f.pause();
                    wantPlay = false;
                    if (wake.isHeld()) wake.release();
                    cb.onCompleted(null);
                    return;
                }
            }
            watch();
        }
    };

    // Only check the speaker while the end of a song is still in its audio buffer.
    // The feeder signals each boundary. Resume also checks for a boundary paused mid-buffer.
    void watch() {
        h.removeCallbacks(watcher);
        Feeder f = feeder;
        if (f == null) return;
        if (f.failed) h.post(watcher);
        else if (wantPlay && (f.ended || (f.feeding != null && f.feeding != cur))) {
            h.postDelayed(watcher, WATCH_MS);
        }
    }

    // ---- The feeder: decode, stretch, write, and remember which sample is which ----

    private static final class Feeder extends Thread {
        private final PcmEngine eng;
        private final Song song;
        private MediaExtractor ex;
        private MediaCodec dec;
        private AudioTrack at;
        private int rate, ch;
        private boolean mp3, positioning, playAfterSeek;
        private long decodedFrames;
        private long firstSampleUs;
        private long startUs;                // media time of the first sample written
        final int durMs;

        volatile Song next;
        volatile float speed = 1f;
        volatile boolean playing, failed;
        private volatile boolean quit, ended;
        private volatile float vol = 1f;
        private volatile long startNs;
        private volatile boolean warm;
        private volatile int leadMs;
        private volatile long playNano;      // speaker timestamps older than the last start are stale
        private volatile long firstMusicFrame = -1;
        private volatile boolean clockRunning;
        private final Runnable startClock = this::startClockAtSpeaker;

        /** What each stretch of written samples is: track frames [t0, t1) hold media [m0, m1) of a song. */
        private static final class Mark {
            final long t0, t1, m0, m1;
            final Song song;
            Mark(long t0, long t1, long m0, long m1, Song s) { this.t0 = t0; this.t1 = t1; this.m0 = m0; this.m1 = m1; song = s; }
        }
        private final ArrayDeque<Mark> marks = new ArrayDeque<>();
        private long written;                // frames written to the track
        private final AudioTimestamp ats = new AudioTimestamp();
        private volatile long tsFrame = -1, tsNano;   // last good speaker timestamp
        private long pausedMediaUs = -1;
        private final java.util.HashMap<Song, Integer> durs = new java.util.HashMap<>();

        private Feeder(PcmEngine eng, Song song, int durMs) {
            super("pcm-feeder");
            setDaemon(true);
            this.eng = eng;
            this.song = song;
            this.durMs = durMs;
            durs.put(song, durMs);
        }

        /** Opens song at startUs. Blocks for a few ms (reads the file header). Null if it cannot be played. */
        static Feeder open(PcmEngine eng, Song s, long startUs) {
            MediaExtractor ex = new MediaExtractor();
            MediaCodec dec = null;
            try {
                ex.setDataSource(eng.ctx, s.uri(), null);
                int track = -1;
                MediaFormat fmt = null;
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
                }
                if (track < 0) throw new IllegalStateException("no audio");
                ex.selectTrack(track);
                long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
                dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
                dec.configure(fmt, null, null, 0);
                dec.start();
                Feeder f = new Feeder(eng, s, (int) (durUs / 1000));
                f.ex = ex;
                f.dec = dec;
                f.rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                f.ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                f.startUs = startUs;
                f.mp3 = MediaFormat.MIMETYPE_AUDIO_MPEG.equals(fmt.getString(MediaFormat.KEY_MIME));
                f.positioning = startUs > 0 && f.mp3;
                if (startUs > 0 && !f.mp3) {
                    // Start a little earlier so compressed formats can fill their decoder history.
                    long openUs = ex.getSampleTime();
                    int preSkip = MediaFormat.MIMETYPE_AUDIO_OPUS.equals(fmt.getString(MediaFormat.KEY_MIME))
                            ? JumpTime.preSkip(fmt.getByteBuffer("csd-0")) : 0;
                    ex.seekTo(Math.max(0, startUs - 150_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    f.firstSampleUs = JumpTime.firstSampleUs(ex.getSampleTime(), openUs, preSkip);
                }
                f.at = f.makeTrack(f.rate);
                f.pausedMediaUs = startUs;
                return f;
            } catch (Exception e) {
                Log.w(TAG, "cannot open " + s.path + ": " + e);
                try { if (dec != null) dec.release(); } catch (Exception ignored) { }
                ex.release();
                return null;
            }
        }

        private AudioTrack makeTrack(int sampleRate) {
            int mask = AudioFormat.CHANNEL_OUT_STEREO;
            int min = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT);
            return new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate).setChannelMask(mask).build())
                    .setBufferSizeInBytes(Math.max(min * 2, sampleRate * 4 / 5))     // about 200 ms
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setSessionId(eng.session)
                    .build();
        }

        void volume(float v) { vol = v; AudioTrack t = at; if (t != null) try { t.setVolume(v); } catch (Exception ignored) { } }

        synchronized void play() {
            if (quit) return;
            // Do not let the speaker run out of samples during a long file lookup.
            if (positioning) { playAfterSeek = true; return; }
            try { playNano = System.nanoTime(); at.play(); playing = true; pausedMediaUs = -1; } catch (Exception e) { Log.w(TAG, "play", e); }
            if (firstMusicFrame >= 0 && !clockRunning) eng.h.post(startClock);
            notifyAll();
        }

        // Android advances a playing media session from its last position and speed.
        // Keep it still through warm-up. Sample the real clock once music reaches the speaker.
        private void startClockAtSpeaker() {
            if (eng.feeder != this || !eng.wantPlay || !playing || clockRunning) return;
            long left = firstMusicFrame - heardFrame(System.nanoTime());
            if (left >= 0) {
                eng.h.postDelayed(startClock, 15 + left * 1000L / rate);
                return;
            }
            clockRunning = true;
            eng.cb.onClockChanged();
        }

        synchronized void pause() {
            playAfterSeek = false;
            if (quit || !playing) return;
            pausedMediaUs = mediaUsAt(System.nanoTime());
            playing = false;
            clockRunning = false;
            eng.h.removeCallbacks(startClock);
            try { at.pause(); } catch (Exception ignored) { }
            tsFrame = -1;
        }

        void quit() {
            quit = true;
            eng.h.removeCallbacks(startClock);
            // Never started (a stale load): its thread will not free the decoder and speaker, so do it here.
            if (getState() == State.NEW) { free(); return; }
            synchronized (this) { notifyAll(); }
            interrupt();
        }

        private void free() {
            try { dec.stop(); } catch (Exception ignored) { }
            try { dec.release(); } catch (Exception ignored) { }
            try { ex.release(); } catch (Exception ignored) { }
            try { at.pause(); at.flush(); at.release(); } catch (Exception ignored) { }
            at = null;
        }

        int durOf(Song s) { Integer d = durs.get(s); return d == null ? 0 : d; }

        /** True when everything written has been heard and nothing more will come. */
        boolean drained() { return ended && playing && heardFrame(System.nanoTime()) >= written - 1; }

        // ---- Which sample is heard at a given moment ----

        /** Track frame at the speaker at time now (System.nanoTime). */
        private synchronized long heardFrame(long now) {
            AudioTrack t = at;
            if (t == null) return 0;
            try {
                if (playing && t.getTimestamp(ats) && ats.framePosition > 0 && ats.nanoTime >= playNano) { tsFrame = ats.framePosition; tsNano = ats.nanoTime; }
            } catch (Exception ignored) { }
            if (tsFrame >= 0) return tsFrame + (playing ? (now - tsNano) * rate / 1_000_000_000L : 0);
            try { return t.getPlaybackHeadPosition() & 0xffffffffL; } catch (Exception e) { return 0; }
        }

        long mediaUsAt(long now) {
            if (!playing && pausedMediaUs >= 0) return pausedMediaUs;
            long p = heardFrame(now);
            synchronized (marks) {
                Mark last = null;
                for (Mark m : marks) {
                    if (p < m.t0) break;
                    last = m;
                    if (p < m.t1) return m.m0 + (m.m1 - m.m0) * (p - m.t0) / Math.max(1, m.t1 - m.t0);
                }
                if (last != null) return last.m1;
                Mark first = marks.peekFirst();
                return first != null ? first.m0 : startUs;
            }
        }

        Song songAt(long now) {
            long p = heardFrame(now);
            synchronized (marks) {
                Song s = null;
                for (Mark m : marks) { if (p < m.t0) break; s = m.song; }
                return s;
            }
        }

        // ---- Feeding ----

        private volatile Song feeding;
        private short[] stereo = new short[0];
        private long feedUs;                  // media time just after the last decoded sample
        private short[] carry = new short[0]; // input samples not yet used by the stretcher
        private double frac;                  // stretcher read position inside carry (frames)

        // The Android MP3 seek table can point to different frames on different
        // versions. Open the same frame on each phone and keep the original codec settings.
        private void positionMp3() {
            int samples = rate >= 32000 ? 1152 : 576;
            long frames = Math.max(0, startUs - 150_000) * rate / (samples * 1_000_000L);
            if (frames == 0) return;
            MediaExtractor tail = new MediaExtractor();
            try (java.io.FileInputStream file = new java.io.FileInputStream(song.path)) {
                ByteBuffer first = ByteBuffer.allocate(8192);
                int n = ex.readSampleData(first, 0);
                if (n <= 0) throw new java.io.IOException("missing MP3 header");
                long pos = dev.player.tags.Mp3Seek.offset(file.getChannel(),
                        java.util.Arrays.copyOf(first.array(), n), rate, frames);
                if (pos < 0) throw new java.io.IOException("unknown MP3 frame");
                tail.setDataSource(file.getFD(), pos, file.getChannel().size() - pos);
                tail.selectTrack(0);
                ex.release();
                ex = tail;
                firstSampleUs = frames * samples * 1_000_000L / rate;
            } catch (Exception e) {
                if (ex == tail) return;
                tail.release();
                ex.seekTo(Math.max(0, startUs - 150_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                firstSampleUs = Math.max(0, ex.getSampleTime());
            }
        }

        // Start a full track so the playback clock does not stall while the
        // first decoder buffers arrive. The countdown includes these frames.
        private int musicBuffer, warmFrames;
        private void prefill() {
            // A cold speaker takes longer to report a reliable first timestamp.
            warmFrames = eng.wantPlay ? rate / 16 : rate / 4;
            // The regular music queue may hold hundreds of milliseconds of
            // silence. Only shorten it during the synchronized countdown.
            musicBuffer = at.getBufferSizeInFrames();
            at.setBufferSizeInFrames(Math.min(musicBuffer, rate / 10));
            int frames = Math.min(at.getBufferSizeInFrames(), rate / 5);
            short[] silence = new short[frames * 2];
            int n = at.write(silence, 0, silence.length, AudioTrack.WRITE_NON_BLOCKING);
            if (n > 0) {
                written = n / 2;
                marks.addLast(new Mark(0, written, startUs, startUs, song));
            }
        }

        // Warm up the real audio path with silence. Once Android reports a hardware
        // timestamp, count down in speaker frames instead of relying on a timer.
        private void prime() throws InterruptedException {
            short[] silence = new short[2 * (rate / 100)];
            while (!quit) {
                long target = startNs;
                if (target == Long.MAX_VALUE) {
                    // The other speakers are still getting ready. Keep the clock
                    // running, so the eventual start is a frame count on each phone.
                    long heard = heardFrame(System.nanoTime());
                    // Use the real output clock as soon as it advances. Keep
                    // the longer fallback for phones without audio timestamps.
                    if (tsFrame >= warmFrames || (tsFrame < 0 && heard >= rate)) {
                        leadMs = (int) Math.max(0, (written - heard) * 1000L / rate);
                        warm = true;
                    }
                    write(silence, startUs, startUs);
                    continue;
                }
                // Without hardware timestamps, project the playback head forward.
                // Only silence still queued counts toward the remaining delay.
                long now = System.nanoTime();
                long heard = heardFrame(now);
                long left = heard - written + (target - now) * rate / 1_000_000_000L;
                if (left <= 0) {
                    Log.d(TAG, "First sample " + (-left * 1000 / rate) + " ms late, queue "
                            + (written - heard) * 1000 / rate + " ms, timestamp " + (tsFrame >= 0));
                    if (musicBuffer > 0) at.setBufferSizeInFrames(musicBuffer);
                    return;
                }
                write(left >= rate / 100 ? silence : new short[2 * (int) left], startUs, startUs);
            }
        }

        @Override public void run() {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); }
            catch (SecurityException ignored) { }
            feeding = song;
            feedUs = startUs;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            try {
                // Leave an unopened playback queue empty until the first start.
                // seekAt may still put timed silence before the first sample.
                if (startUs == 0) {
                    synchronized (this) { while (!quit && !playing) wait(); }
                }
                if (positioning) {
                    positionMp3();
                    synchronized (this) {
                        positioning = false;
                        if (playAfterSeek) play();
                    }
                }
                while (!quit) {
                    // Fill available decoder buffers before waiting for output.
                    // The first seek needs several packets of decoder history.
                    while (!inputDone) {
                        int i = dec.dequeueInputBuffer(0);
                        if (i < 0) break;
                        ByteBuffer b = dec.getInputBuffer(i);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true; }
                        else { dec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                    int o = dec.dequeueOutputBuffer(info, 5000);
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat f = dec.getOutputFormat();
                        ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        continue;
                    }
                    if (o < 0) continue;
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (info.size > 0) {
                        ByteBuffer out = dec.getOutputBuffer(o);
                        out.position(info.offset).limit(info.offset + info.size);
                        short[] pcm = toStereo(out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(), info.size / 2);
                        dec.releaseOutputBuffer(o, false);
                        // Android versions disagree about MP3 output timestamps after
                        // trimming encoder padding. Count the samples actually returned.
                        long ptsUs = firstSampleUs + decodedFrames * 1_000_000L / rate;
                        decodedFrames += pcm.length / 2;
                        int skip = 0;                                       // exact start after a jump
                        if (ptsUs < startUs && feeding == song) {
                            skip = (int) Math.min(pcm.length / 2, (startUs - ptsUs) * rate / 1_000_000L);
                            ptsUs = startUs;
                        }
                        if (skip < pcm.length / 2) {
                            if (skip > 0) pcm = java.util.Arrays.copyOfRange(pcm, skip * 2, pcm.length);
                            if (startNs != 0) { prime(); startNs = 0; }
                            stretchAndWrite(pcm, ptsUs);
                        }
                    } else dec.releaseOutputBuffer(o, false);
                    if (eos) {
                        boolean more = openNextGapless();
                        if (!more) {
                            flushCarry();
                            ended = true;
                        }
                        eng.h.post(eng::watch);
                        if (!more) { waitWhileQuiet(); return; }
                        inputDone = false;
                    }
                }
            } catch (InterruptedException ignored) {
            } catch (Exception e) {
                if (!quit) { Log.w(TAG, "feeder", e); failed = true; eng.h.post(eng::watch); }
            } finally {
                free();
            }
        }

        private void waitWhileQuiet() throws InterruptedException {
            synchronized (this) { while (!quit) wait(); }
        }

        /** At the end of a song: go on with the next one in the same stream, if the format matches. */
        private boolean openNextGapless() {
            Song n = next;
            if (n == null) return false;
            MediaExtractor e2 = new MediaExtractor();
            MediaCodec d2 = null;
            try {
                e2.setDataSource(eng.ctx, n.uri(), null);
                MediaFormat fmt = null;
                for (int i = 0; i < e2.getTrackCount(); i++) {
                    MediaFormat f = e2.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) { e2.selectTrack(i); fmt = f; break; }
                }
                if (fmt == null || fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) != rate) { e2.release(); return false; }
                d2 = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
                d2.configure(fmt, null, null, 0);
                d2.start();
                flushCarry();
                try { dec.stop(); dec.release(); } catch (Exception ignored) { }
                ex.release();
                dec = d2;
                ex = e2;
                ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                durs.put(n, fmt.containsKey(MediaFormat.KEY_DURATION) ? (int) (fmt.getLong(MediaFormat.KEY_DURATION) / 1000) : 0);
                feeding = n;
                firstSampleUs = decodedFrames = 0;
                feedUs = 0;
                return true;
            } catch (Exception e) {
                Log.w(TAG, "next " + n.path + ": " + e);
                try { if (d2 != null) d2.release(); } catch (Exception ignored) { }
                e2.release();
                return false;
            }
        }

        private short[] toStereo(java.nio.ShortBuffer sb, int samples) {
            int c = Math.max(1, ch), frames = samples / c;
            // write() consumes the packet before the decoder supplies the next one.
            if (stereo.length != frames * 2) stereo = new short[frames * 2];
            if (c == 2) { sb.get(stereo); return stereo; }
            short[] o = stereo;
            for (int f = 0; f < frames; f++) {
                short l = sb.get(f * c), r = c > 1 ? sb.get(f * c + 1) : l;
                o[2 * f] = l;
                o[2 * f + 1] = r;
            }
            return o;
        }

        /**
         * Stretches by 1/speed (linear, between neighbour samples) and writes. A speed of 1.002 shortens
         * the sound by 0.2 %: a 2 ms shift per second, far below what anyone can hear as pitch.
         */
        private void stretchAndWrite(short[] in, long inStartUs) throws InterruptedException {
            feedUs = inStartUs + (long) (in.length / 2) * 1_000_000L / rate;
            float sp = speed;
            // At normal speed there is no need to copy or interpolate the samples.
            if (sp == 1f && carry.length == 0 && frac == 0) {
                write(in, inStartUs, feedUs);
                return;
            }
            short[] buf = new short[carry.length + in.length];
            System.arraycopy(carry, 0, buf, 0, carry.length);
            System.arraycopy(in, 0, buf, carry.length, in.length);
            int frames = buf.length / 2;
            long bufStartUs = inStartUs - (long) (carry.length / 2) * 1_000_000L / rate;
            int outFrames = (int) Math.floor((frames - 1 - frac) / sp);
            if (outFrames <= 0) { carry = buf; return; }
            short[] out = new short[outFrames * 2];
            double pos = frac;
            for (int k = 0; k < outFrames; k++, pos += sp) {
                int i = (int) pos;
                double t = pos - i;
                out[2 * k] = (short) (buf[2 * i] + (buf[2 * i + 2] - buf[2 * i]) * t);
                out[2 * k + 1] = (short) (buf[2 * i + 1] + (buf[2 * i + 3] - buf[2 * i + 1]) * t);
            }
            long m0 = bufStartUs + (long) (frac * 1_000_000L / rate);
            long m1 = bufStartUs + (long) (pos * 1_000_000L / rate);
            int used = (int) pos;
            frac = pos - used;
            carry = java.util.Arrays.copyOfRange(buf, used * 2, buf.length);
            write(out, m0, m1);
        }

        private void flushCarry() throws InterruptedException {
            if (carry.length == 0) return;
            long m0 = feedUs - (long) (carry.length / 2) * 1_000_000L / rate;
            short[] c = carry;
            carry = new short[0];
            frac = 0;
            write(c, m0, feedUs);
        }

        /** Writes out to the track (waits while paused and full) and remembers what it is. */
        private void write(short[] out, long m0, long m1) throws InterruptedException {
            int frames = out.length / 2;
            long heard = heardFrame(System.nanoTime());
            synchronized (marks) {
                marks.addLast(new Mark(written, written + frames, m0, m1, feeding));
                while (marks.size() > 2 && marks.peekFirst().t1 < heard - rate) marks.removeFirst();
            }
            int off = 0;
            while (off < out.length && !quit) {
                AudioTrack t = at;
                int n = t.write(out, off, out.length - off, AudioTrack.WRITE_NON_BLOCKING);
                if (n < 0) throw new IllegalStateException("write " + n);
                off += n;
                if (off < out.length) {
                    synchronized (this) {
                        // Keep short waits for a timed start. Then sleep until about a third of
                        // the speaker queue (200 ms or more) has played, and refill it in one go.
                        if (!quit && playing) wait(startNs != 0 ? 10
                                : Math.max(30, Math.min(70, t.getBufferSizeInFrames() * 1000L / rate / 3)));
                        while (!quit && !playing) wait();
                    }
                }
            }
            if (firstMusicFrame < 0 && m1 > m0 && !quit) {
                firstMusicFrame = written;
                eng.h.post(startClock);
            }
            written += frames;
        }
    }
}
