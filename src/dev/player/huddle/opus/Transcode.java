package dev.player.huddle.opus;

import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Makes a small Opus copy of a lossless song (FLAC, WAV, AIFF) for quick sharing.
 * 160 kbps stereo Opus sounds almost the same as the original at about a tenth of the size.
 * Tags, cover art and lyrics go into the new file. Runs on a background thread.
 */
public final class Transcode {
    private static final String TAG = "HuddleOpus";
    public static final int BITRATE = 160_000;
    private static final int OUT_RATE = 48_000;

    private Transcode() { }

    /** True for lossless files, where Opus saves a lot of space. Lossy files stay as they are. */
    public static boolean worthIt(File f) {
        String n = f.getName().toLowerCase();
        return n.endsWith(".flac") || n.endsWith(".wav") || n.endsWith(".wave") || n.endsWith(".aif") || n.endsWith(".aiff");
    }

    /** Writes dest (.opus). Returns false on any problem; dest is then not created. */
    public static boolean toOpus(File src, File dest) { return toOpus(src, dest, BITRATE); }

    /** Same, with a chosen bitrate (stereo bits per second). */
    public static boolean toOpus(File src, File dest, int bitrate) {
        File part = new File(dest.getPath() + ".part");
        long t0 = System.nanoTime();
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null, enc = null;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(part), 256 * 1024)) {
            ex.setDataSource(src.getPath());
            MediaFormat inFmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ex.selectTrack(i); inFmt = f; break; }
            }
            if (inFmt == null) return false;
            dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME));
            dec.configure(inFmt, null, null, 0);
            dec.start();

            Job job = new Job(out, tags(src), bitrate);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false;
            int rate = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), chIn = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            while (true) {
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
                    if (enc == null) enc = job.start(rate, chIn);
                    ShortBuffer sb = dec.getOutputBuffer(o).order(ByteOrder.nativeOrder()).asShortBuffer();
                    sb.position(info.offset / 2);
                    sb.limit((info.offset + info.size) / 2);
                    short[] pcm = new short[sb.remaining()];
                    sb.get(pcm);
                    dec.releaseOutputBuffer(o, false);
                    job.feed(pcm, chIn);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
            if (enc == null) return false;
            job.end();
            out.flush();
        } catch (Exception e) {
            Log.w(TAG, "cannot convert " + src.getName(), e);
            part.delete();
            return false;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Exception ignored) { }
            try { if (enc != null) { enc.stop(); enc.release(); } } catch (Exception ignored) { }
            ex.release();
        }
        boolean ok = part.renameTo(dest);
        Log.i(TAG, src.getName() + ": " + src.length() / 1024 + " KB -> " + dest.length() / 1024 + " KB in "
                + (System.nanoTime() - t0) / 1_000_000 + " ms (resample " + Job.rsNs / 1_000_000 + " ms, encoder " + Job.encNs / 1_000_000 + " ms)");
        Job.rsNs = Job.encNs = 0;
        return ok;
    }

    /** One conversion: resampler, Opus encoder and Ogg writer. */
    private static final class Job {
        static long rsNs, encNs;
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

        MediaCodec start(int rate, int chIn) throws Exception {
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
            return enc;
        }

        void feed(short[] pcm, int chIn) throws Exception {
            short[] s = pcm;
            int frames = pcm.length / chIn;
            if (chIn > 2) {                         // fold surround sound into stereo
                s = new short[frames * 2];
                for (int i = 0; i < frames; i++) {
                    int l = 0, r = 0;
                    for (int c = 0; c < chIn; c++) { if ((c & 1) == 0) l += pcm[i * chIn + c]; else r += pcm[i * chIn + c]; }
                    s[i * 2] = (short) Math.max(-32768, Math.min(32767, l / ((chIn + 1) / 2)));
                    s[i * 2 + 1] = (short) Math.max(-32768, Math.min(32767, r / (chIn / 2)));
                }
            }
            long t = System.nanoTime();
            float[] f = rs.passthrough() ? toFloat(s) : rs.process(s, frames);
            rsNs += System.nanoTime() - t;
            push(f);
        }

        void end() throws Exception {
            if (!rs.passthrough()) push(rs.finish());
            writeInput(true);
            drain(true);
            writer().finish(writer().preSkip() + framesOut);
        }

        private void push(float[] f) throws Exception {
            if (pendingLen + f.length > pending.length) {
                short[] n = new short[Math.max(pending.length * 2, pendingLen + f.length)];
                System.arraycopy(pending, 0, n, 0, pendingLen);
                pending = n;
            }
            for (float v : f) {
                float x = v * 32767f;
                pending[pendingLen++] = (short) Math.max(-32768, Math.min(32767, Math.round(x)));
            }
            framesOut += f.length / ch;
            long t = System.nanoTime();
            writeInput(false);
            drain(false);
            encNs += System.nanoTime() - t;
        }

        /** Moves waiting samples into the encoder; on end, also sends the end flag. */
        private void writeInput(boolean eos) throws Exception {
            int off = 0;
            while (off < pendingLen || eos) {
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

        private static float[] toFloat(short[] s) {
            float[] f = new float[s.length];
            for (int i = 0; i < s.length; i++) f[i] = s[i] / 32768f;
            return f;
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
    private static List<String> tags(File src) {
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
