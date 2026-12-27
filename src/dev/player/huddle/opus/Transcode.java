package dev.player.huddle.opus;

import android.graphics.BitmapFactory;
import dev.player.huddle.SongExtras;
import dev.player.huddle.core.Diag;
import dev.player.library.Song;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Makes an Opus copy on the phone that shares the song.
 * Tags, cover art and lyrics go into the new file. Runs on a background thread.
 */
public final class Transcode {
    private static final String TAG = "HuddleOpus";
    public static final int BITRATE = 160_000;
    private static final int OUT_RATE = 48_000;

    private Transcode() { }

    /** Writes dest (.opus). Returns false on any problem; dest is then not created. */
    public static boolean toOpus(File src, File dest) { return toOpus(src, dest, BITRATE); }

    /** Same, with a chosen bitrate (stereo bits per second). */
    public static boolean toOpus(File src, File dest, int bitrate) {
        return toOpus(src, dest, bitrate, () -> false);
    }

    public static boolean toOpus(File src, File dest, int bitrate, BooleanSupplier cancelled) {
        return toOpus(src, dest, bitrate, cancelled, null);
    }

    public static boolean toOpus(File src, File dest, int bitrate, BooleanSupplier cancelled,
                                 java.util.function.Consumer<File> opened) {
        return toOpus(src, dest, bitrate, cancelled, opened, null, null);
    }

    public static boolean toOpus(File src, File dest, int bitrate, BooleanSupplier cancelled,
                                 java.util.function.Consumer<File> opened, Song song, SongExtras extras) {
        if (cancelled.getAsBoolean()) return false;
        File part = new File(dest.getPath() + ".part");
        long t0 = System.nanoTime();
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        Job job;
        String type = "unknown", step = "open";
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(part), opened == null ? 256 * 1024 : 32 * 1024);
             Pipeline encoder = new Pipeline(job = new Job(out, tags(src, song, extras), bitrate))) {
            if (opened != null) opened.accept(part);
            ex.setDataSource(src.getPath());
            MediaFormat inFmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ex.selectTrack(i); inFmt = f; break; }
            }
            if (inFmt == null) throw new IOException("No audio track");
            type = inFmt.getString(MediaFormat.KEY_MIME);
            step = "decoder";
            dec = MediaCodec.createDecoderByType(type);
            dec.configure(inFmt, null, null, 0);
            dec.start();
            step = "convert";

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false;
            int rate = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), chIn = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            while (true) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (cancelled.getAsBoolean()) throw new CancellationException();
                boolean fed = false;
                while (!inEos) {                       // fill every free input slot, no waiting
                    int i = dec.dequeueInputBuffer(0);
                    if (i < 0) break;
                    ByteBuffer b = dec.getInputBuffer(i);
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true; }
                    else { dec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    fed = true;
                }
                int o = dec.dequeueOutputBuffer(info, fed ? 0 : 2000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat f = dec.getOutputFormat();
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    chIn = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) != 2)
                        throw new IllegalStateException("not 16-bit output");
                } else if (o >= 0) {
                    ShortBuffer sb = dec.getOutputBuffer(o).order(ByteOrder.nativeOrder()).asShortBuffer();
                    sb.position(info.offset / 2);
                    sb.limit((info.offset + info.size) / 2);
                    boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    encoder.submit(sb, rate, chIn, last);
                    dec.releaseOutputBuffer(o, false);
                    if (last) break;
                }
            }
            encoder.finish();
            if (cancelled.getAsBoolean()) throw new CancellationException();
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            else if (!(e instanceof CancellationException)) {
                Log.w(TAG, "cannot convert " + src.getName(), e);
                Throwable t = e.getCause() == null ? e : e.getCause();
                StackTraceElement[] at = t.getStackTrace();
                // The log can leave the phone. Never write the file name or the message text.
                Diag.log("opus", "cannot convert " + type + " step=" + step + " " + t.getClass().getSimpleName()
                        + (at.length > 0 ? " at " + at[0].getMethodName() + ":" + at[0].getLineNumber() : "")
                        + " readable=" + src.canRead());
            }
            part.delete();
            return false;
        } finally {
            // A decoder in an error state refuses stop. Release it anyway, or the next songs find none left.
            if (dec != null) {
                try { dec.stop(); } catch (Exception ignored) { }
                try { dec.release(); } catch (Exception ignored) { }
            }
            ex.release();
        }
        boolean ok = part.renameTo(dest);
        if (!ok) part.delete();
        Log.i(TAG, src.getName() + ": " + src.length() / 1024 + " KB -> " + dest.length() / 1024 + " KB in "
                + (System.nanoTime() - t0) / 1_000_000 + " ms (resample " + job.rsNs / 1_000_000 + " ms, encoder " + job.encNs / 1_000_000 + " ms)");
        return ok;
    }

    // Keep decoding while Opus works on the previous samples. The two queues
    // share a fixed pool so even a long, high-rate track uses bounded memory.
    private static final class Pipeline implements AutoCloseable {
        private static final class Block {
            short[] pcm = new short[0];
            int samples, channels;
            boolean last;
        }

        private static final int BLOCKS = 8;
        private final ArrayBlockingQueue<Block> free = new ArrayBlockingQueue<>(BLOCKS);
        private final ArrayBlockingQueue<Block> ready = new ArrayBlockingQueue<>(BLOCKS);
        private final FutureTask<Void> result;
        private final Thread worker;
        private int inputRate;

        Pipeline(Job job) {
            for (int i = 0; i < BLOCKS; i++) free.add(new Block());
            result = new FutureTask<>(() -> {
                try {
                    while (true) {
                        Block b = ready.take();
                        if (job.enc == null) job.start(inputRate, b.channels);
                        job.feed(b.pcm, b.samples, b.channels);
                        if (b.last) break;
                        free.add(b);
                    }
                    job.end();
                    return null;
                } finally {
                    if (job.enc != null) {
                        try { job.enc.stop(); } catch (Exception ignored) { }
                        job.enc.release();
                    }
                }
            });
            worker = new Thread(result, "huddle-opus");
        }

        void submit(ShortBuffer samples, int rate, int channels, boolean last) throws Exception {
            if (inputRate == 0) {
                inputRate = rate;
                worker.start();
            }
            Block b;
            while ((b = free.poll(100, TimeUnit.MILLISECONDS)) == null) {
                if (result.isDone()) result.get(); // propagate a failed encoder to the decoder
            }
            b.samples = samples.remaining();
            if (b.pcm.length < b.samples) b.pcm = new short[b.samples];
            samples.get(b.pcm, 0, b.samples);
            b.channels = channels;
            b.last = last;
            ready.add(b);
        }

        void finish() throws Exception { result.get(); }

        @Override public void close() {
            if (!result.isDone()) worker.interrupt();
            boolean interrupted = false;
            while (worker.isAlive()) {
                try { worker.join(); } catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** One conversion: resampler, Opus encoder and Ogg writer. */
    private static final class Job {
        long rsNs, encNs;
        private final OutputStream out;
        private final List<String> comments;
        private MediaCodec enc;
        private Resampler rs;
        private int ch;
        private byte[] head;
        private OggOpusWriter writer;
        private long granule, framesOut, ptsFrames;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private short[] pending = new short[0];
        private int pendingLen;

        private final int bitrate;

        Job(OutputStream out, List<String> comments, int bitrate) { this.out = out; this.comments = comments; this.bitrate = bitrate; }

        void start(int rate, int chIn) throws Exception {
            ch = Math.min(2, chIn);
            rs = new Resampler(rate, OUT_RATE, ch);
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, OUT_RATE, ch);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate * ch / 2);
            f.setInteger(MediaFormat.KEY_COMPLEXITY, 5);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, OUT_RATE * 2 * ch / 2);   // half a second per piece
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            head = OggOpusWriter.head(ch, 312, rate);
        }

        void feed(short[] pcm, int samples, int chIn) throws Exception {
            short[] s = pcm;
            int frames = samples / chIn;
            if (chIn > 2) {                         // fold surround sound into stereo
                s = new short[frames * 2];
                for (int i = 0; i < frames; i++) {
                    int l = 0, r = 0;
                    for (int c = 0; c < chIn; c++) { if ((c & 1) == 0) l += pcm[i * chIn + c]; else r += pcm[i * chIn + c]; }
                    s[i * 2] = (short) Math.max(-32768, Math.min(32767, l / ((chIn + 1) / 2)));
                    s[i * 2 + 1] = (short) Math.max(-32768, Math.min(32767, r / (chIn / 2)));
                }
            }
            if (rs.passthrough()) {
                // The decoder already produced the exact 48 kHz PCM the encoder needs.
                reserve(frames * ch);
                System.arraycopy(s, 0, pending, pendingLen, frames * ch);
                pendingLen += frames * ch;
                framesOut += frames;
            } else {
                long t = System.nanoTime();
                float[] f = rs.process(s, frames);
                rsNs += System.nanoTime() - t;
                push(f);
            }
            // Batch small decoder outputs. writeInput still respects the codec's actual buffer size.
            if (pendingLen >= OUT_RATE * ch / 10) {
                long t = System.nanoTime();
                writeInput(false);
                drain(false);
                encNs += System.nanoTime() - t;
            }
        }

        void end() throws Exception {
            if (!rs.passthrough()) push(rs.finish());
            writeInput(false); // Flush the final short batch before the empty end marker.
            writeInput(true);
            drain(true);
            writer().finish(writer().preSkip() + framesOut);
        }

        private void reserve(int samples) {
            if (pendingLen + samples > pending.length) {
                short[] n = new short[Math.max(pending.length * 2, pendingLen + samples)];
                System.arraycopy(pending, 0, n, 0, pendingLen);
                pending = n;
            }
        }

        private void push(float[] f) {
            reserve(f.length);
            for (float v : f) {
                float x = v * 32767f;
                pending[pendingLen++] = (short) Math.max(-32768, Math.min(32767, Math.round(x)));
            }
            framesOut += f.length / ch;
        }

        /** Moves waiting samples into the encoder; on end, also sends the end flag. */
        private void writeInput(boolean eos) throws Exception {
            int off = 0;
            while (off < pendingLen || eos) {
                if (Thread.interrupted()) throw new InterruptedException();
                int i = enc.dequeueInputBuffer(0);
                if (i < 0) { drain(false); i = enc.dequeueInputBuffer(2000); if (i < 0) continue; }
                ByteBuffer b = enc.getInputBuffer(i);
                b.clear();
                int room = b.remaining() / 2 / ch * ch;
                int n = Math.min(room, pendingLen - off);
                b.order(ByteOrder.nativeOrder()).asShortBuffer().put(pending, off, n);
                off += n;
                long pts = ptsFrames * 1_000_000L / OUT_RATE;
                ptsFrames += n / ch;
                boolean last = eos && off >= pendingLen;
                enc.queueInputBuffer(i, 0, n * 2, pts, last ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                if (last) break;
            }
            System.arraycopy(pending, off, pending, 0, pendingLen - off);
            pendingLen -= off;
        }

        private void drain(boolean untilEnd) throws Exception {
            while (true) {
                if (Thread.interrupted()) throw new InterruptedException();
                int o = enc.dequeueOutputBuffer(info, untilEnd ? 2000 : 0);
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (untilEnd) continue; return; }
                if (o < 0) continue;
                ByteBuffer b = enc.getOutputBuffer(o);
                byte[] p = new byte[info.size];
                b.position(info.offset);
                b.get(p);
                boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    byte[] h = findHead(p);
                    if (h != null) head = h;
                } else if (p.length > 0) {
                    granule += OggOpusWriter.samplesIn(p, p.length);
                    writer().add(p, p.length, granule);
                }
                enc.releaseOutputBuffer(o, false);
                if (end) return;
            }
        }

        private OggOpusWriter writer() throws Exception {
            if (writer == null) writer = new OggOpusWriter(out, head, comments);
            return writer;
        }

        /** The encoder's setup data holds a real OpusHead (with its true start delay). */
        private static byte[] findHead(byte[] p) {
            byte[] magic = "OpusHead".getBytes(StandardCharsets.US_ASCII);
            outer:
            for (int i = 0; i + 19 <= p.length; i++) {
                for (int k = 0; k < 8; k++) if (p[i + k] != magic[k]) continue outer;
                byte[] h = new byte[19];
                System.arraycopy(p, i, h, 0, 19);
                return h;
            }
            return null;
        }
    }

    /** Tags for the new file: all FLAC tags as they are, else the basic tags and the cover. */
    private static List<String> tags(File src, Song song, SongExtras extras) {
        List<String> out = originalTags(src);
        if (extras == null) return out;
        // Folder images, downloaded covers and timed MP3 lyrics are absent from Android's basic tags.
        try {
            String lyrics = extras.lyrics(song);
            if (lyrics != null && lyrics.length() < 262144 && !out.contains("LYRICS=" + lyrics))
                add(out, "LYRICS", lyrics);
            if (out.stream().noneMatch(t -> t.startsWith("METADATA_BLOCK_PICTURE="))) {
                byte[] image = extras.cover(song);
                if (image != null) out.add("METADATA_BLOCK_PICTURE=" + picture(image));
            }
        } catch (Exception ignored) { } // Optional details must not stop a song.
        return out;
    }

    private static List<String> originalTags(File src) {
        List<String> t = FlacTags.read(src);
        if (!t.isEmpty()) return t;
        ArrayList<String> out = new ArrayList<>();
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(src.getPath());
            add(out, "TITLE", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            add(out, "ARTIST", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            add(out, "ALBUM", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            add(out, "ALBUMARTIST", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
            add(out, "GENRE", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE));
            add(out, "DATE", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR));
            add(out, "TRACKNUMBER", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
            byte[] art = r.getEmbeddedPicture();
            if (art != null && art.length < 4_000_000) out.add("METADATA_BLOCK_PICTURE=" + picture(art));
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        return out;
    }

    private static void add(List<String> out, String k, String v) { if (v != null && !v.trim().isEmpty()) out.add(k + "=" + v.trim()); }

    /** A FLAC picture block (front cover), as Opus tags expect it. */
    private static String picture(byte[] img) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(img, 0, img.length, o);
        String mime = o.outMimeType != null ? o.outMimeType : "image/jpeg";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(b);
        d.writeInt(3);                                   // front cover
        byte[] m = mime.getBytes(StandardCharsets.US_ASCII);
        d.writeInt(m.length); d.write(m);
        d.writeInt(0);                                   // no description
        d.writeInt(Math.max(0, o.outWidth)); d.writeInt(Math.max(0, o.outHeight));
        d.writeInt(24); d.writeInt(0);
        d.writeInt(img.length); d.write(img);
        return Base64.getEncoder().encodeToString(b.toByteArray());
    }
}
