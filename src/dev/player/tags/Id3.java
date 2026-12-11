package dev.player.tags;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * ID3v2.2 / 2.3 / 2.4 reader for lyrics (USLT, SYLT) and ReplayGain (TXXX).
 * Handles text encodings, tag and frame unsynchronisation, extended headers,
 * compressed frames, data length indicators, and the iTunes v2.4 size bug.
 */
final class Id3 {
    private Id3() {}

    /** One SYLT entry. */
    static final class Sync {
        final String text;
        final long time;
        Sync(String text, long time) { this.text = text; this.time = time; }
    }

    /** Raw SYLT times in MPEG frames (format 1) need the frame length; kept until stream info is known. */
    static final class Result {
        List<Sync> sylt;
        boolean syltInFrames;
    }

    /**
     * Parses an ID3v2 tag at pos. Returns the number of bytes the tag takes (0 if there is no tag).
     * Fills t and r. Never reads frames it does not need.
     */
    static long parse(RandomAccessFile f, long pos, Tags t, Result r) throws IOException {
        if (pos + 10 > f.length()) return 0;
        byte[] h = Bin.read(f, pos, 10);
        if (!Bin.is(h, 0, "ID3")) return 0;
        int ver = Bin.u8(h, 3), flags = Bin.u8(h, 5);
        int size = Bin.synchsafe(h, 6);
        boolean footer = ver >= 4 && (flags & 0x10) != 0;
        long total = 10L + size + (footer ? 10 : 0);
        if (ver < 2 || ver > 4 || Bin.u8(h, 3) == 0xFF) return total;
        long end = Math.min(f.length(), pos + 10 + size);
        boolean tagUnsync = (flags & 0x80) != 0;

        if (tagUnsync && ver < 4) {
            // v2.2/2.3: the whole tag body is unsynchronised; frame sizes refer to the decoded bytes.
            int n = (int) Math.min(end - pos - 10, Bin.MAX_BLOCK * 2L);
            byte[] body = unsync(Bin.read(f, pos + 10, n), 0, n);
            Walker w = new MemWalker(body);
            walk(w, ver, flags, t, r, false);
        } else {
            walk(new FileWalker(f, pos + 10, end), ver, flags, t, r, tagUnsync);
        }
        return total;
    }

    // ---------------------------------------------------------------- frame walking

    /** Reads bytes of the tag body by offset, from memory or the file. */
    interface Walker {
        long size();
        byte[] read(long off, int n) throws IOException;
    }

    static final class MemWalker implements Walker {
        final byte[] b;
        MemWalker(byte[] b) { this.b = b; }
        public long size() { return b.length; }
        public byte[] read(long off, int n) {
            byte[] o = new byte[n];
            System.arraycopy(b, (int) off, o, 0, n);
            return o;
        }
    }

    static final class FileWalker implements Walker {
        final RandomAccessFile f;
        final long start, end;
        FileWalker(RandomAccessFile f, long start, long end) { this.f = f; this.start = start; this.end = end; }
        public long size() { return end - start; }
        public byte[] read(long off, int n) throws IOException { return Bin.read(f, start + off, n); }
    }

    private static void walk(Walker w, int ver, int tagFlags, Tags t, Result r, boolean tagUnsyncV4) throws IOException {
        long size = w.size();
        long p = 0;
        int hdr = ver == 2 ? 6 : 10;
        if ((tagFlags & 0x40) != 0 && ver >= 3 && size >= 4) {
            byte[] e = w.read(0, 4);
            long ext = ver == 3 ? Bin.be32(e, 0) + 4 : Bin.synchsafe(e, 0);
            if (ext < 4 || ext > size) return;
            p = ext;
        }
        while (p + hdr <= size) {
            byte[] fh = w.read(p, hdr);
            if (fh[0] == 0) break; // padding
            String id = Bin.ascii(fh, 0, ver == 2 ? 3 : 4);
            if (!validId(id)) break;
            long len;
            int fflags = 0;
            if (ver == 2) {
                len = Bin.be24(fh, 3);
            } else if (ver == 3) {
                len = Bin.be32(fh, 4);
                fflags = Bin.be16(fh, 8);
            } else {
                len = Bin.synchsafe(fh, 4);
                fflags = Bin.be16(fh, 8);
                // iTunes once wrote plain 32-bit sizes in v2.4 tags. If the synchsafe size points
                // at garbage but the plain size points at a frame (or the end), use the plain size.
                long plain = Bin.be32(fh, 4);
                if (plain != len && !nextOk(w, p + hdr + len, size, hdr) && nextOk(w, p + hdr + plain, size, hdr)) len = plain;
            }
            if (len < 0 || p + hdr + len > size) break;
            if (wanted(id) && len > 0 && len <= Bin.MAX_BLOCK) {
                byte[] data = w.read(p + hdr, (int) len);
                data = decodeFrame(data, ver, fflags, tagUnsyncV4);
                if (data != null) frame(id, data, t, r);
            }
            p += hdr + len;
        }
    }

    private static boolean nextOk(Walker w, long at, long size, int hdr) throws IOException {
        if (at == size) return true;
        if (at > size) return false;
        if (at + hdr > size) return true; // tail padding shorter than a header
        byte[] b = w.read(at, Math.min(4, (int) (size - at)));
        if (b[0] == 0) return true; // padding
        return b.length == 4 && validId(Bin.ascii(b, 0, 4));
    }

    private static boolean validId(String id) {
        if (id.length() < 3) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))) return false;
        }
        return true;
    }

    private static boolean wanted(String id) {
        switch (id) {
            case "USLT": case "ULT": case "SYLT": case "SLT": case "TXXX": case "TXX": return true;
            default: return false;
        }
    }

    /** Undoes frame flags. Returns null for frames we cannot read (encrypted). */
    private static byte[] decodeFrame(byte[] d, int ver, int fl, boolean tagUnsyncV4) {
        if (ver == 3) {
            boolean compressed = (fl & 0x0080) != 0, encrypted = (fl & 0x0040) != 0, grouped = (fl & 0x0020) != 0;
            if (encrypted) return null;
            int skip = (compressed ? 4 : 0) + (grouped ? 1 : 0);
            if (skip > d.length) return null;
            byte[] body = slice(d, skip);
            return compressed ? inflate(body) : body;
        }
        if (ver == 4) {
            boolean grouped = (fl & 0x0040) != 0, compressed = (fl & 0x0008) != 0, encrypted = (fl & 0x0004) != 0,
                    unsync = (fl & 0x0002) != 0 || tagUnsyncV4, dli = (fl & 0x0001) != 0;
            if (encrypted) return null;
            int skip = (grouped ? 1 : 0) + (dli ? 4 : 0);
            if (skip > d.length) return null;
            byte[] body = slice(d, skip);
            if (unsync) body = unsync(body, 0, body.length);
            return compressed ? inflate(body) : body;
        }
        return d;
    }

    private static byte[] slice(byte[] d, int from) {
        if (from == 0) return d;
        byte[] o = new byte[d.length - from];
        System.arraycopy(d, from, o, 0, o.length);
        return o;
    }

    /** Removes the 0x00 inserted after every 0xFF. */
    static byte[] unsync(byte[] b, int off, int n) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(n);
        int end = off + n;
        for (int i = off; i < end; i++) {
            o.write(b[i]);
            if ((b[i] & 0xFF) == 0xFF && i + 1 < end && b[i + 1] == 0) i++;
        }
        return o.toByteArray();
    }

    private static byte[] inflate(byte[] d) {
        Inflater inf = new Inflater();
        try {
            inf.setInput(d);
            ByteArrayOutputStream o = new ByteArrayOutputStream(d.length * 3);
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                o.write(buf, 0, n);
                if (o.size() > Bin.MAX_BLOCK) break;
            }
            return o.toByteArray();
        } catch (DataFormatException e) {
            return null;
        } finally {
            inf.end();
        }
    }

    // ---------------------------------------------------------------- frames

    private static void frame(String id, byte[] d, Tags t, Result r) {
        if (d.length < 1) return;
        int enc = Bin.u8(d, 0);
        if (enc > 3) return;
        switch (id) {
            case "USLT": case "ULT": {
                if (d.length < 4) return;
                int descEnd = term(d, 4, enc);
                String text = clean(decode(d, descEnd + width(enc), d.length, enc));
                if (Tags.notBlank(text) && (t.lyrics == null || text.length() > t.lyrics.length())) t.lyrics = text;
                break;
            }
            case "SYLT": case "SLT": {
                if (d.length < 6) return;
                int fmt = Bin.u8(d, 4);
                int p = term(d, 6, enc) + width(enc);
                List<Sync> list = new ArrayList<>();
                while (p < d.length) {
                    int e = term(d, p, enc);
                    String text = decode(d, p, e, enc);
                    p = e + width(enc);
                    if (p + 4 > d.length) break;
                    long time = Bin.be32(d, p);
                    p += 4;
                    list.add(new Sync(text, time));
                }
                if (!list.isEmpty() && (r.sylt == null || list.size() > r.sylt.size())) {
                    r.sylt = list;
                    r.syltInFrames = fmt == 1;
                }
                break;
            }
            case "TXXX": case "TXX": {
                int descEnd = term(d, 1, enc);
                String desc = decode(d, 1, descEnd, enc);
                String value = clean(decode(d, descEnd + width(enc), d.length, enc));
                int nul = value.indexOf('\0');
                if (nul >= 0) value = value.substring(0, nul);
                t.field(desc, value);
                break;
            }
            default: break;
        }
    }

    private static int width(int enc) { return enc == 1 || enc == 2 ? 2 : 1; }

    /** Index of the string terminator starting at from (or d.length). */
    private static int term(byte[] d, int from, int enc) {
        if (width(enc) == 1) {
            for (int i = from; i < d.length; i++) if (d[i] == 0) return i;
            return d.length;
        }
        for (int i = from; i + 1 < d.length; i += 2) if (d[i] == 0 && d[i + 1] == 0) return i;
        return d.length;
    }

    static String decode(byte[] d, int from, int to, int enc) {
        if (from >= to || from >= d.length) return "";
        to = Math.min(to, d.length);
        Charset cs;
        switch (enc) {
            case 1: {
                // UTF-16 with BOM; tolerate a missing BOM (assume little endian, the common writer bug).
                if (to - from >= 2) {
                    int b0 = Bin.u8(d, from), b1 = Bin.u8(d, from + 1);
                    if (b0 == 0xFF && b1 == 0xFE) return new String(d, from + 2, to - from - 2, StandardCharsets.UTF_16LE);
                    if (b0 == 0xFE && b1 == 0xFF) return new String(d, from + 2, to - from - 2, StandardCharsets.UTF_16BE);
                }
                cs = StandardCharsets.UTF_16LE;
                break;
            }
            case 2: cs = StandardCharsets.UTF_16BE; break;
            case 3: cs = StandardCharsets.UTF_8; break;
            default: cs = StandardCharsets.ISO_8859_1; break;
        }
        return new String(d, from, to - from, cs);
    }

    /** Strips stray NULs and a leading BOM. */
    private static String clean(String s) {
        if (s.startsWith("﻿")) s = s.substring(1);
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == '\0') e--;
        return s.substring(0, e);
    }

    // ---------------------------------------------------------------- SYLT -> LRC

    /** Turns SYLT entries (times in ms) into LRC text, with word tags when entries are syllables. */
    static String syltToLrc(List<Sync> list, double msPerUnit) {
        // Syllable style: line starts are marked by a leading newline. Otherwise one entry per line.
        int nl = 0;
        for (Sync s : list) if (s.text.startsWith("\n") || s.text.startsWith("\r")) nl++;
        boolean syllables = nl >= 2 && nl < list.size() * 0.9;
        StringBuilder out = new StringBuilder();
        if (!syllables) {
            for (Sync s : list) {
                String time = stamp((long) (s.time * msPerUnit));
                boolean any = false;
                for (String part : s.text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
                    if (part.trim().isEmpty()) continue;
                    out.append('[').append(time).append(']').append(part.trim()).append('\n');
                    any = true;
                }
                if (!any) out.append('[').append(time).append("]\n"); // a gap
            }
            return out.toString();
        }
        StringBuilder line = null;
        for (Sync s : list) {
            String text = s.text;
            long ms = (long) (s.time * msPerUnit);
            boolean start = text.startsWith("\n") || text.startsWith("\r") || line == null;
            if (start) {
                if (line != null) out.append(line).append('\n');
                text = text.replaceFirst("^[\r\n]+", "");
                line = new StringBuilder().append('[').append(stamp(ms)).append(']');
            }
            line.append('<').append(stamp(ms)).append('>').append(text.replace('\n', ' ').replace('\r', ' '));
        }
        if (line != null) out.append(line).append('\n');
        return out.toString();
    }

    /** mm:ss.xxx */
    static String stamp(long ms) {
        if (ms < 0) ms = 0;
        return String.format(Locale.ROOT, "%02d:%02d.%03d", ms / 60000, (ms / 1000) % 60, ms % 1000);
    }
}
