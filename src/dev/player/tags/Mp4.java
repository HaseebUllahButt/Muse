package dev.player.tags;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** MP4 / M4A atoms: (c)lyr lyrics, "----" freeform ReplayGain, and the audio sample entry. */
final class Mp4 {
    private Mp4() {}

    private static final class State {
        long mdat;
        boolean audioTrack;
        long trackScale, trackDuration;
        long movieScale, movieDuration;
        long esdsBitrate;
        /** Names from a QuickTime "keys" atom; ilst items then use 1-based indexes as their type. */
        java.util.List<String> keys;
    }

    static void parse(RandomAccessFile f, Tags t) throws IOException {
        State s = new State();
        walk(f, 0, f.length(), 0, t, s);
        if (t.durationMs <= 0) {
            if (s.trackScale > 0 && s.trackDuration > 0) t.durationMs = s.trackDuration * 1000 / s.trackScale;
            else if (s.movieScale > 0 && s.movieDuration > 0) t.durationMs = s.movieDuration * 1000 / s.movieScale;
        }
        if (s.esdsBitrate > 0 && !t.lossless) t.bitrate = (int) Math.round(s.esdsBitrate / 1000.0);
        else if (s.mdat > 0 && t.durationMs > 0) t.bitrate = (int) Math.round(s.mdat * 8.0 / t.durationMs);
    }

    private static void walk(RandomAccessFile f, long start, long end, int depth, Tags t, State s) throws IOException {
        long p = start;
        for (int guard = 0; guard < 10000 && p + 8 <= end; guard++) {
            byte[] h = Bin.read(f, p, 8);
            long size = Bin.be32(h, 0);
            String type = Bin.ascii(h, 4, 4);
            int hdr = 8;
            if (size == 1) {
                if (p + 16 > end) return;
                size = Bin.be64(Bin.read(f, p + 8, 8), 0);
                hdr = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < hdr || p + size > end) {
                if (type.equals("mdat")) s.mdat += end - p - hdr; // truncated file
                return;
            }
            long body = p + hdr, bodyEnd = p + size;
            switch (type) {
                case "ilst":
                    ilst(f, body, bodyEnd, t, s);
                    break;
                case "keys":
                    if (size - hdr < 1 << 20) s.keys = keys(Bin.read(f, body, (int) (size - hdr)));
                    break;
                case "moov": case "udta": case "mdia": case "minf": case "stbl":
                    walk(f, body, bodyEnd, depth + 1, t, s);
                    break;
                case "trak":
                    if (t.codec == null) {
                        s.audioTrack = false;
                        walk(f, body, bodyEnd, depth + 1, t, s);
                    }
                    break;
                case "meta": {
                    // ISO style has 4 bytes of version/flags; QuickTime style goes straight to children.
                    byte[] v = Bin.read(f, body, Math.min(12, (int) (bodyEnd - body)));
                    boolean full = v.length >= 12 && !Bin.is(v, 4, "hdlr");
                    walk(f, body + (full ? 4 : 0), bodyEnd, depth + 1, t, s);
                    break;
                }
                case "mdat": s.mdat += size - hdr; break;
                case "mvhd": {
                    byte[] b = Bin.read(f, body, (int) Math.min(32, size - hdr));
                    if (b.length >= 20 && b[0] == 0) { s.movieScale = Bin.be32(b, 12); s.movieDuration = Bin.be32(b, 16); }
                    else if (b.length >= 32) { s.movieScale = Bin.be32(b, 20); s.movieDuration = Bin.be64(b, 24); }
                    break;
                }
                case "mdhd": {
                    byte[] b = Bin.read(f, body, (int) Math.min(32, size - hdr));
                    if (b.length >= 20 && b[0] == 0) { s.trackScale = Bin.be32(b, 12); s.trackDuration = Bin.be32(b, 16); }
                    else if (b.length >= 32) { s.trackScale = Bin.be32(b, 20); s.trackDuration = Bin.be64(b, 24); }
                    break;
                }
                case "stsd":
                    if (size - hdr >= 16 && size - hdr < 1 << 20) sampleEntry(Bin.read(f, body, (int) (size - hdr)), t, s);
                    break;
                default: break;
            }
            p += size;
        }
    }

    /** Metadata items: (c)lyr, "----" freeform, or numbered items named by a "keys" atom. */
    private static void ilst(RandomAccessFile f, long p, long end, Tags t, State s) throws IOException {
        for (int guard = 0; guard < 10000 && p + 8 <= end; guard++) {
            byte[] h = Bin.read(f, p, 8);
            long size = Bin.be32(h, 0);
            if (size < 8 || p + size > end) return;
            int n = (int) Math.min(size - 8, Integer.MAX_VALUE);
            String type = Bin.ascii(h, 4, 4);
            long index = Bin.be32(h, 4);
            if (type.equals("----")) {
                if (n < 1 << 20) freeform(Bin.read(f, p + 8, n), t);
            } else if (type.equals("\u00a9lyr")) {
                if (n < Bin.MAX_BLOCK) {
                    String v = dataString(Bin.read(f, p + 8, n));
                    if (Tags.notBlank(v)) t.lyrics = v;
                }
            } else if (s.keys != null && index >= 1 && index <= s.keys.size() && n < Bin.MAX_BLOCK) {
                String name = s.keys.get((int) index - 1);
                int dot = name.lastIndexOf('.');
                t.field(dot >= 0 ? name.substring(dot + 1) : name, dataString(Bin.read(f, p + 8, n)));
            }
            p += size;
        }
    }

    private static java.util.List<String> keys(byte[] b) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (b.length < 8) return out;
        long count = Bin.be32(b, 4);
        int p = 8;
        for (long i = 0; i < count && p + 8 <= b.length; i++) {
            int sz = (int) Bin.be32(b, p);
            if (sz < 8 || p + sz > b.length) break;
            out.add(new String(b, p + 8, sz - 8, StandardCharsets.UTF_8));
            p += sz;
        }
        return out;
    }

    /** stsd: version/flags(4) count(4) then the first sample entry. */
    private static void sampleEntry(byte[] b, Tags t, State s) {
        if (b.length < 8 + 36) return;
        int e = 8;
        long esize = Bin.be32(b, e);
        String fmt = Bin.ascii(b, e + 4, 4);
        int ch = Bin.be16(b, e + 24);
        int bits = Bin.be16(b, e + 26);
        int rate = (int) (Bin.be32(b, e + 32) >>> 16);
        String codec;
        boolean lossless = false;
        switch (fmt) {
            case "mp4a": codec = "AAC"; break;
            case "alac": codec = "ALAC"; lossless = true; break;
            case "fLaC": codec = "FLAC"; lossless = true; break;
            case "Opus": codec = "OPUS"; break;
            case "ac-3": codec = "AC3"; break;
            case "ec-3": codec = "EAC3"; break;
            case ".mp3": codec = "MP3"; break;
            case "samr": codec = "AMR"; break;
            default: return; // not an audio track (e.g. a picture track)
        }
        t.codec = codec;
        t.lossless = lossless;
        t.channels = ch;
        t.sampleRate = rate;
        if (lossless) t.bitsPerSample = bits;
        s.audioTrack = true;
        // Child boxes of the sample entry start after the 36-byte audio sample entry header.
        int end = (int) Math.min(b.length, e + esize);
        int p = e + 36;
        while (p + 8 <= end) {
            int sz = (int) Bin.be32(b, p);
            String type = Bin.ascii(b, p + 4, 4);
            if (sz < 8 || p + sz > end) break;
            if (type.equals("esds")) esds(b, p + 12, p + sz, t, s);
            else if (type.equals("alac") && sz >= 36) {
                // magic cookie: version/flags(4) frameLength(4) compatVersion(1) bitDepth(1) pb mb kb ch(1) maxRun(2) maxFrame(4) avgBitRate(4) rate(4)
                int c = p + 12;
                t.bitsPerSample = Bin.u8(b, c + 5);
                t.channels = Bin.u8(b, c + 9);
                long r = Bin.be32(b, c + 20);
                if (r > 0) t.sampleRate = (int) r;
            } else if (type.equals("dfLa") && sz >= 12 + 4 + 34) {
                Vorbis.streamInfo(b, p + 16, t);
            }
            p += sz;
        }
    }

    /** MPEG-4 elementary stream descriptor: reads the average bitrate and the AAC profile. */
    private static void esds(byte[] b, int p, int end, Tags t, State s) {
        while (p < end) {
            int tag = Bin.u8(b, p++);
            int len = 0;
            for (int i = 0; i < 4 && p < end; i++) {
                int c = Bin.u8(b, p++);
                len = (len << 7) | (c & 0x7F);
                if ((c & 0x80) == 0) break;
            }
            if (tag == 0x03) {
                if (p + 3 > end) return;
                int flags = Bin.u8(b, p + 2);
                p += 3;
                if ((flags & 0x80) != 0) p += 2;
                if ((flags & 0x40) != 0 && p < end) p += 1 + Bin.u8(b, p);
                if ((flags & 0x20) != 0) p += 2;
                continue; // children follow
            }
            if (tag == 0x04) {
                if (p + 13 > end) return;
                int oti = Bin.u8(b, p);
                if (oti == 0x69 || oti == 0x6B) t.codec = "MP3";
                long avg = Bin.be32(b, p + 9);
                if (avg > 0) s.esdsBitrate = avg;
                p += 13;
                continue; // DecoderSpecificInfo follows
            }
            if (tag == 0x05) {
                if (p < end && "AAC".equals(t.codec)) {
                    int aot = Bin.u8(b, p) >> 3;
                    if (aot == 5 || aot == 29) t.codec = "HE-AAC";
                    else if (aot == 42) t.codec = "xHE-AAC";
                }
                return;
            }
            p += len;
        }
    }

    /** "----" atom: mean, name, data children. */
    private static void freeform(byte[] b, Tags t) {
        String name = null, value = null;
        int p = 0;
        while (p + 8 <= b.length) {
            int sz = (int) Bin.be32(b, p);
            String type = Bin.ascii(b, p + 4, 4);
            if (sz < 8 || p + sz > b.length) break;
            if (type.equals("name") && sz >= 12) name = new String(b, p + 12, sz - 12, StandardCharsets.UTF_8);
            else if (type.equals("data") && sz >= 16) value = new String(b, p + 16, sz - 16, StandardCharsets.UTF_8);
            p += sz;
        }
        if (name != null && value != null) t.field(name, value);
    }

    /** First "data" child as text. */
    private static String dataString(byte[] b) {
        int p = 0;
        while (p + 8 <= b.length) {
            int sz = (int) Bin.be32(b, p);
            if (sz < 8 || p + sz > b.length) break;
            if (Bin.is(b, p + 4, "data") && sz >= 16) {
                int type = (int) (Bin.be32(b, p + 8) & 0xFFFFFF);
                return new String(b, p + 16, sz - 16, type == 2 ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_8);
            }
            p += sz;
        }
        return null;
    }
}
