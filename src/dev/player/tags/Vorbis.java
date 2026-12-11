package dev.player.tags;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** FLAC metadata, Ogg (Vorbis, Opus, FLAC) headers, and Vorbis comments. */
final class Vorbis {
    private Vorbis() {}

    /** Longest comment we keep in memory; bigger ones (embedded pictures) are skipped. */
    private static final int MAX_FIELD = 1 << 20;

    /** Reads a Vorbis comment block (vendor + fields) from in. Skips huge fields such as pictures. */
    static void comments(InputStream in, Tags t) throws IOException {
        long vendor = Bin.le32(in);
        if (vendor < 0 || vendor > MAX_FIELD) return;
        Bin.skip(in, vendor);
        long count = Bin.le32(in);
        if (count > 100000) return;
        for (long i = 0; i < count; i++) {
            long len = Bin.le32(in);
            if (len > Integer.MAX_VALUE) return;
            if (len > MAX_FIELD) {
                Bin.skip(in, len);
                continue;
            }
            byte[] b = new byte[(int) len];
            Bin.readFully(in, b, 0, b.length);
            String s = new String(b, StandardCharsets.UTF_8);
            int eq = s.indexOf('=');
            if (eq > 0) t.field(s.substring(0, eq), s.substring(eq + 1));
        }
    }

    // ---------------------------------------------------------------- FLAC

    /** Parses native FLAC starting at pos ("fLaC"). */
    static void flac(RandomAccessFile f, long pos, Tags t) throws IOException {
        t.codec = "FLAC";
        t.lossless = true;
        long p = pos + 4, len = f.length();
        long audioStart = len;
        for (int guard = 0; guard < 128 && p + 4 <= len; guard++) {
            byte[] h = Bin.read(f, p, 4);
            boolean last = (h[0] & 0x80) != 0;
            int type = h[0] & 0x7F;
            int size = Bin.be24(h, 1);
            if (type == 0 && size >= 34) streamInfo(Bin.read(f, p + 4, 34), 0, t);
            else if (type == 4 && size <= Bin.MAX_BLOCK) comments(new java.io.ByteArrayInputStream(Bin.read(f, p + 4, size)), t);
            p += 4 + size;
            if (last) { audioStart = p; break; }
        }
        if (t.durationMs > 0 && audioStart < len) t.bitrate = (int) Math.round((len - audioStart) * 8.0 / t.durationMs);
    }

    /** FLAC STREAMINFO block at b[o]. */
    static void streamInfo(byte[] b, int o, Tags t) {
        // bytes 10..17: rate(20) channels-1(3) bps-1(5) total samples(36)
        long x = Bin.be64(b, o + 10);
        int rate = (int) (x >>> 44);
        int ch = (int) ((x >>> 41) & 7) + 1;
        int bps = (int) ((x >>> 36) & 31) + 1;
        long samples = x & 0xFFFFFFFFFL;
        t.sampleRate = rate;
        t.channels = ch;
        t.bitsPerSample = bps;
        if (rate > 0 && samples > 0) t.durationMs = samples * 1000 / rate;
    }

    // ---------------------------------------------------------------- Ogg

    /** Parses an Ogg file starting at pos ("OggS"). */
    static void ogg(RandomAccessFile f, long pos, Tags t) throws IOException {
        OggStream in = new OggStream(f, pos);
        byte[] first = in.firstPacketPrefix(64);
        if (first == null) return;
        long serial = in.serial;
        int preskip = 0, rate = 0;
        int kind;
        if (Bin.is(first, 0, "\u0001vorbis") && first.length >= 30) {
            kind = 1;
            t.codec = "VORBIS";
            t.channels = Bin.u8(first, 11);
            rate = (int) Bin.le32(first, 12);
            long nominal = Bin.le32(first, 20);
            if (nominal > 0 && nominal < 10_000_000) t.bitrate = (int) Math.round(nominal / 1000.0);
        } else if (Bin.is(first, 0, "OpusHead") && first.length >= 19) {
            kind = 2;
            t.codec = "OPUS";
            t.channels = Bin.u8(first, 9);
            preskip = Bin.le16(first, 10);
            rate = 48000; // Opus always decodes at 48 kHz
        } else if (Bin.is(first, 0, "\u007fFLAC") && first.length >= 51 && Bin.is(first, 9, "fLaC")) {
            kind = 3;
            t.codec = "FLAC";
            t.lossless = true;
            streamInfo(first, 17, t);
            rate = t.sampleRate;
        } else {
            return;
        }
        t.sampleRate = rate;
        long tagsEnd;
        // The comment packet starts on the next page.
        InputStream s = in.packets();
        byte[] magic = new byte[kind == 2 ? 8 : kind == 1 ? 7 : 4];
        try {
            Bin.readFully(s, magic, 0, magic.length);
            boolean ok = kind == 1 ? Bin.is(magic, 0, "\u0003vorbis")
                    : kind == 2 ? Bin.is(magic, 0, "OpusTags")
                    : (magic[0] & 0x7F) == 4;
            if (ok) comments(s, t);
        } catch (IOException ignored) {
            // truncated comments: keep what we have
        }
        tagsEnd = in.pageEnd;

        // Length from the last page's granule position.
        long len = f.length();
        byte[] tail = Bin.read(f, Math.max(pos, len - 65536), (int) Math.min(65536, len - pos));
        long granule = -1;
        for (int i = tail.length - 27; i >= 0; i--) {
            if (Bin.is(tail, i, "OggS") && Bin.le32(tail, i + 14) == serial) { granule = Bin.le64(tail, i + 6); break; }
        }
        if (granule > 0 && rate > 0) {
            t.durationMs = (granule - (kind == 2 ? preskip : 0)) * 1000 / rate;
            // Vorbis has a nominal bitrate in its header; the others are measured from the audio size.
            if (t.durationMs > 0 && (kind != 1 || t.bitrate <= 0))
                t.bitrate = (int) Math.round((len - Math.min(tagsEnd, len)) * 8.0 / t.durationMs);
        }
    }

    /** Reads pages of one logical Ogg stream as a byte stream (packet boundaries are ignored). */
    static final class OggStream {
        final RandomAccessFile f;
        long next;          // file offset of the next page
        long serial = -1;
        long pageEnd;       // end of the last page read
        private byte[] page;
        private int pagePos;

        OggStream(RandomAccessFile f, long pos) { this.f = f; this.next = pos; }

        /** Reads the first page and returns the start of its first packet. */
        byte[] firstPacketPrefix(int n) throws IOException {
            if (!nextPage()) return null;
            int m = Math.min(n, page.length);
            byte[] o = new byte[m];
            System.arraycopy(page, 0, o, 0, m);
            page = null;
            return o;
        }

        /** Stream over the payload of the following pages. */
        InputStream packets() {
            return new InputStream() {
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
                }

                @Override public int read(byte[] b, int off, int len) throws IOException {
                    while (page == null || pagePos >= page.length) if (!nextPage()) return -1;
                    int n = Math.min(len, page.length - pagePos);
                    System.arraycopy(page, pagePos, b, off, n);
                    pagePos += n;
                    return n;
                }

                @Override public long skip(long n) throws IOException {
                    long done = 0;
                    while (done < n) {
                        if (page == null || pagePos >= page.length) {
                            // Skip whole pages cheaply without reading the payload when possible.
                            if (!nextPage()) break;
                        }
                        int k = (int) Math.min(n - done, page.length - pagePos);
                        pagePos += k;
                        done += k;
                    }
                    return done;
                }
            };
        }

        private boolean nextPage() throws IOException {
            long len = f.length();
            for (int guard = 0; guard < 100000; guard++) {
                if (next + 27 > len) return false;
                byte[] h = Bin.read(f, next, 27);
                if (!Bin.is(h, 0, "OggS")) return false;
                int segs = Bin.u8(h, 26);
                byte[] table = Bin.read(f, next + 27, segs);
                int body = 0;
                for (byte s : table) body += s & 0xFF;
                long start = next + 27 + segs;
                long ser = Bin.le32(h, 14);
                next = start + body;
                if (serial == -1) serial = ser;
                if (ser != serial) continue;
                if (start + body > len) return false;
                page = Bin.read(f, start, body);
                pagePos = 0;
                pageEnd = next;
                return true;
            }
            return false;
        }
    }
}
