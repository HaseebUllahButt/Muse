package dev.player.audio;

import android.content.Context;
import android.database.Cursor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.OpenableColumns;
import android.util.Log;
import android.util.LruCache;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Builds a seekbar waveform (one height 0..1 per bar) for a song.
 *
 * <ul>
 * <li>Source is a file path ("/storage/...") or a Uri string ("content://...", "file://...").</li>
 * <li>Long songs are sampled: seek to the middle of each bar, decode ~60 ms, take the RMS.
 *     Short songs (under 20 s) are decoded fully.</li>
 * <li>Results are cached on disk (cacheDir/waveforms, keyed by source + size + last-modified + bars)
 *     and in memory.</li>
 * <li>A new request for a different song cancels the old one. Callbacks come on the main thread.
 *     If decoding fails the callback still comes, with a stable fake wave.</li>
 * </ul>
 */
public final class WaveformExtractor {

    public interface Callback {
        /** Main thread. {@code heights} has one value in [0..1] per bar; it is the caller's copy. */
        void onWaveform(String source, float[] heights);
    }

    private static final String TAG = "WaveformExtractor";
    private static final int MAGIC = 0x57415645; // "WAVE"
    private static final int VERSION = 1;
    private static final int MAX_BARS = 4096;
    private static final long WINDOW_US = 60_000L;
    private static final long FULL_DECODE_LIMIT_US = 20_000_000L;
    private static final long OUTPUT_TIMEOUT_US = 2_000L;
    private static final int MAX_IDLE_LOOPS = 250; // ~0.5 s without progress = stuck
    private static final int MAX_STUCK_WINDOWS = 3;

    private final Context app;
    private final File cacheDir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, float[]> memory = new LruCache<>(64);
    private final Object lock = new Object();
    private Job current; // guarded by lock
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        }, "waveform");
        t.setDaemon(true);
        return t;
    });

    public WaveformExtractor(Context context) {
        Context a = context.getApplicationContext();
        app = a != null ? a : context;
        cacheDir = new File(app.getCacheDir(), "waveforms");
    }

    // ---------------------------------------------------------------- public API

    /** Same as {@link #request(String, int, Callback)} for a Uri. */
    public void request(Uri uri, int bars, Callback callback) {
        request(sourceOf(uri), bars, callback);
    }

    /**
     * Asks for the waveform of {@code source}. Cancels any running request for a different song.
     * A repeat request for the song already in progress just swaps in the new callback.
     */
    public void request(String source, int bars, Callback callback) {
        if (source == null || callback == null) throw new IllegalArgumentException("null source/callback");
        final int n = Math.max(1, Math.min(MAX_BARS, bars));
        final float[] hit = memory.get(memoryKey(source, n));
        final Job job;
        synchronized (lock) {
            if (current != null && !current.cancelled && current.source.equals(source) && current.bars == n) {
                current.callback = callback;
                return;
            }
            if (current != null) current.cancelled = true;
            job = new Job(source, n, callback);
            current = job;
        }
        if (hit != null) {
            deliver(job, hit);
            return;
        }
        try {
            worker.execute(() -> run(job));
        } catch (RejectedExecutionException e) {
            deliver(job, WaveMath.fake(source, n)); // after shutdown()
        }
    }

    /** Waveform already in memory, or null. Never touches disk. */
    public float[] peek(String source, int bars) {
        float[] v = memory.get(memoryKey(source, Math.max(1, Math.min(MAX_BARS, bars))));
        return v == null ? null : v.clone();
    }

    /** Drops the running request (its callback will not be called). */
    public void cancel() {
        synchronized (lock) {
            if (current != null) current.cancelled = true;
            current = null;
        }
    }

    /** Cancels and stops the worker thread. */
    public void shutdown() {
        cancel();
        worker.shutdownNow();
    }

    /** The stable placeholder wave used when a song cannot be decoded. */
    public static float[] fakeWave(String source, int bars) {
        return WaveMath.fake(source, bars);
    }

    /** Turns a Uri into the source string used by this class (plain path for file:// Uris). */
    public static String sourceOf(Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) return uri.getPath();
        return uri.toString();
    }

    // ---------------------------------------------------------------- job handling

    private static final class Job {
        final String source;
        final int bars;
        volatile boolean cancelled;
        Callback callback; // guarded by lock

        Job(String source, int bars, Callback callback) {
            this.source = source;
            this.bars = bars;
            this.callback = callback;
        }
    }

    private void deliver(final Job job, final float[] heights) {
        main.post(() -> {
            Callback cb;
            synchronized (lock) {
                if (job.cancelled) return;
                cb = job.callback;
                if (current == job) current = null;
            }
            cb.onWaveform(job.source, heights.clone());
        });
    }

    private void run(Job job) {
        if (job.cancelled) return;
        float[] result = null;
        try {
            File file = cacheFile(job.source, job.bars);
            result = readCache(file, job.bars);
            if (result == null) {
                long t0 = System.nanoTime();
                float[] raw = decode(job);
                if (job.cancelled) return;
                if (raw != null) {
                    result = WaveMath.normalise(raw);
                    writeCache(file, result);
                }
                Log.d(TAG, "decoded in " + (System.nanoTime() - t0) / 1_000_000 + " ms: " + job.source);
            }
        } catch (Exception e) {
            Log.w(TAG, "waveform failed for " + job.source, e);
        }
        if (job.cancelled) return;
        if (result != null) memory.put(memoryKey(job.source, job.bars), result);
        else result = WaveMath.fake(job.source, job.bars);
        deliver(job, result);
    }

    private static String memoryKey(String source, int bars) {
        return source + '#' + bars;
    }

    // ---------------------------------------------------------------- disk cache

    private File cacheFile(String source, int bars) {
        long[] st = stat(source);
        String key = source + '|' + st[0] + '|' + st[1] + '|' + bars + '|' + VERSION;
        return new File(cacheDir, sha1(key) + ".wf");
    }

    /** {size, lastModified}; -1 where unknown. */
    private long[] stat(String source) {
        long size = -1, modified = -1;
        try {
            Uri uri = source.startsWith("/") ? null : Uri.parse(source);
            if (uri == null || "file".equals(uri.getScheme())) {
                File f = new File(uri == null ? source : uri.getPath());
                size = f.length();
                modified = f.lastModified();
            } else {
                try (Cursor c = app.getContentResolver().query(uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        size = column(c, OpenableColumns.SIZE);
                        modified = column(c, "date_modified");               // MediaStore, seconds
                        if (modified < 0) modified = column(c, "last_modified"); // documents, ms
                    }
                }
            }
        } catch (Exception ignored) {
            // unknown size/date only weakens the cache key
        }
        return new long[] {size, modified};
    }

    private static long column(Cursor c, String name) {
        int i = c.getColumnIndex(name);
        if (i < 0 || c.isNull(i)) return -1;
        try {
            return c.getLong(i);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static float[] readCache(File f, int bars) {
        if (!f.isFile()) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION || in.readInt() != bars) return null;
            byte[] b = new byte[bars];
            in.readFully(b);
            return WaveMath.unpack(b);
        } catch (IOException e) {
            f.delete();
            return null;
        }
    }

    private static void writeCache(File f, float[] heights) {
        File dir = f.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) return;
        File tmp = new File(dir, f.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(heights.length);
            out.write(WaveMath.pack(heights));
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    private static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    // ---------------------------------------------------------------- decoding

    /** Raw RMS per bar, or null if nothing could be decoded (or the job was cancelled). */
    private float[] decode(Job job) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            if (job.source.startsWith("/")) {
                ex.setDataSource(job.source);
            } else {
                Uri uri = Uri.parse(job.source);
                if ("file".equals(uri.getScheme())) ex.setDataSource(uri.getPath());
                else ex.setDataSource(app, uri, null);
            }
            MediaFormat format = null;
            String mime = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    ex.selectTrack(i);
                    format = f;
                    mime = m;
                    break;
                }
            }
            if (format == null) return null;
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) : -1;
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            Decoder d = new Decoder(ex, codec, format, job);
            return durationUs >= FULL_DECODE_LIMIT_US ? d.sampled(durationUs) : d.full();
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                codec.release();
            }
            ex.release();
        }
    }

    private interface Sink {
        /** Gets the sum of squares and sample count of one decoded buffer. Return true to stop. */
        boolean accept(double sumSquares, int samples);
    }

    /** Drives MediaExtractor + MediaCodec in synchronous mode. */
    private static final class Decoder {
        final MediaExtractor ex;
        final MediaCodec codec;
        final Job job;
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int channels, sampleRate, encoding = AudioFormat.ENCODING_PCM_16BIT;
        boolean inputEos, gotOutput;
        double blockSum;
        int blockCount;

        Decoder(MediaExtractor ex, MediaCodec codec, MediaFormat format, Job job) {
            this.ex = ex;
            this.codec = codec;
            this.job = job;
            channels = intOf(format, MediaFormat.KEY_CHANNEL_COUNT, 2);
            sampleRate = intOf(format, MediaFormat.KEY_SAMPLE_RATE, 44100);
        }

        /** Long songs: one short window per bar, skipping ahead with seekTo. */
        float[] sampled(long durationUs) {
            int bars = job.bars;
            float[] out = new float[bars];
            long windowUs = Math.max(20_000L, Math.min(WINDOW_US, durationUs / bars));
            final double[] acc = new double[2];
            boolean any = false;
            int stuck = 0;
            for (int i = 0; i < bars; i++) {
                if (job.cancelled) return null;
                long centre = (long) ((i + 0.5) * durationUs / bars);
                if (gotOutput) {
                    codec.flush(); // safe once the codec has produced output (it keeps its setup data)
                    inputEos = false;
                } else if (inputEos) {
                    return null; // fed the whole stream and never got audio
                }
                ex.seekTo(Math.max(0, centre - windowUs / 2), MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                final long wantFrames = Math.max(256L, sampleRate * windowUs / 1_000_000L);
                acc[0] = 0;
                acc[1] = 0;
                // Skip the first buffer after a seek: decoders often output priming silence or a glitch there.
                boolean ok = pump(1, (sum, n) -> {
                    acc[0] += sum;
                    acc[1] += n;
                    return acc[1] >= wantFrames * Math.max(1, channels);
                });
                if (!ok && !job.cancelled && (!gotOutput || ++stuck > MAX_STUCK_WINDOWS)) return null;
                if (acc[1] > 0) {
                    out[i] = (float) Math.sqrt(acc[0] / acc[1]);
                    any = true;
                } else {
                    out[i] = i > 0 ? out[i - 1] : 0f; // e.g. window past the real end
                }
            }
            return any ? out : null;
        }

        /** Short songs (or unknown length): decode everything, one RMS per buffer, then resample. */
        float[] full() {
            final float[][] list = {new float[256]};
            final int[] size = {0};
            pump(0, (sum, n) -> {
                if (size[0] == list[0].length) list[0] = Arrays.copyOf(list[0], size[0] * 2);
                list[0][size[0]++] = (float) Math.sqrt(sum / n);
                return false;
            });
            if (job.cancelled || size[0] == 0) return null;
            return WaveMath.resample(Arrays.copyOf(list[0], size[0]), job.bars);
        }

        /** Feeds and drains until the sink is happy or the stream ends. False if stuck or cancelled. */
        boolean pump(int skipBuffers, Sink sink) {
            int idle = 0;
            while (!job.cancelled) {
                boolean progress = false;
                if (!inputEos) {
                    int in = codec.dequeueInputBuffer(0);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        int size = buf == null ? -1 : ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEos = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, Math.max(0, ex.getSampleTime()), 0);
                            ex.advance();
                        }
                        progress = true;
                    }
                }
                int out = codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US);
                if (out >= 0) {
                    progress = true;
                    gotOutput = true;
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    boolean done = false;
                    if (info.size > 0) {
                        if (skipBuffers > 0) {
                            skipBuffers--;
                        } else {
                            ByteBuffer o = codec.getOutputBuffer(out);
                            if (o != null && consume(o)) done = sink.accept(blockSum, blockCount);
                        }
                    }
                    codec.releaseOutputBuffer(out, false);
                    if (eos || done) return true;
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat f = codec.getOutputFormat();
                    channels = intOf(f, MediaFormat.KEY_CHANNEL_COUNT, channels);
                    sampleRate = intOf(f, MediaFormat.KEY_SAMPLE_RATE, sampleRate);
                    encoding = intOf(f, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                    progress = true;
                }
                if (progress) idle = 0;
                else if (++idle > MAX_IDLE_LOOPS) return false;
            }
            return false;
        }

        /** Sum of squares (samples scaled to -1..1) of one PCM buffer into blockSum / blockCount. */
        private boolean consume(ByteBuffer o) {
            o.position(info.offset);
            o.limit(info.offset + info.size);
            ByteBuffer b = o.slice().order(ByteOrder.nativeOrder());
            double sum = 0;
            int n;
            switch (encoding) {
                case AudioFormat.ENCODING_PCM_FLOAT: {
                    FloatBuffer f = b.asFloatBuffer();
                    n = f.remaining();
                    for (int i = 0; i < n; i++) {
                        float v = f.get(i);
                        sum += v * v;
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_32BIT: {
                    IntBuffer ib = b.asIntBuffer();
                    n = ib.remaining();
                    for (int i = 0; i < n; i++) {
                        double v = ib.get(i) / 2147483648.0;
                        sum += v * v;
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_24BIT_PACKED: {
                    n = b.remaining() / 3;
                    for (int i = 0; i < n; i++) {
                        int p = i * 3;
                        int x = (b.get(p) & 0xFF) | ((b.get(p + 1) & 0xFF) << 8) | (b.get(p + 2) << 16);
                        double v = x / 8388608.0;
                        sum += v * v;
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_8BIT: {
                    n = b.remaining();
                    for (int i = 0; i < n; i++) {
                        double v = ((b.get(i) & 0xFF) - 128) / 128.0;
                        sum += v * v;
                    }
                    break;
                }
                default: { // 16-bit, the normal case
                    ShortBuffer s = b.asShortBuffer();
                    n = s.remaining();
                    for (int i = 0; i < n; i++) {
                        double v = s.get(i) / 32768.0;
                        sum += v * v;
                    }
                }
            }
            blockSum = sum;
            blockCount = n;
            return n > 0;
        }

        private static int intOf(MediaFormat f, String key, int fallback) {
            try {
                return f.containsKey(key) ? f.getInteger(key) : fallback;
            } catch (RuntimeException e) {
                return fallback;
            }
        }
    }
}
