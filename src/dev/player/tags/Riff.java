package dev.player.tags;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** WAV (RIFF) and AIFF chunks, APEv2 tags. */
final class Riff {
    private Riff() {}

    static void wav(RandomAccessFile f, Tags t, Id3.Result r) throws IOException {
        long len = f.length(), p = 12, data = 0;
        int byteRate = 0;
        for (int guard = 0; guard < 1000 && p + 8 <= len; guard++) {
            byte[] h = Bin.read(f, p, 8);
            String id = Bin.ascii(h, 0, 4);
            long size = Bin.le32(h, 4);
            if (id.equals("fmt ") && size >= 16) {
                byte[] b = Bin.read(f, p + 8, 16);
                int fmt = Bin.le16(b, 0);
                t.channels = Bin.le16(b, 2);
                t.sampleRate = (int) Bin.le32(b, 4);
                byteRate = (int) Bin.le32(b, 8);
                t.bitsPerSample = Bin.le16(b, 14);
                t.codec = fmt == 0x55 ? "MP3" : "WAV";
                t.lossless = fmt == 1 || fmt == 3 || fmt == 0xFFFE;
            } else if (id.equals("data")) {
                data = Math.min(size, len - p - 8);
            } else if (id.equalsIgnoreCase("id3 ")) {
                Id3.parse(f, p + 8, t, r);
            }
            p += 8 + size + (size & 1);
        }
        if (byteRate > 0 && data > 0) t.durationMs = data * 1000 / byteRate;
        if (byteRate > 0) t.bitrate = Math.round(byteRate * 8 / 1000f);
    }

    static void aiff(RandomAccessFile f, Tags t, Id3.Result r) throws IOException {
        long len = f.length(), p = 12;
        for (int guard = 0; guard < 1000 && p + 8 <= len; guard++) {
            byte[] h = Bin.read(f, p, 8);
            String id = Bin.ascii(h, 0, 4);
            long size = Bin.be32(h, 4);
            if (id.equals("COMM") && size >= 18) {
                byte[] b = Bin.read(f, p + 8, 18);
                t.channels = Bin.be16(b, 0);
                long frames = Bin.be32(b, 2);
                t.bitsPerSample = Bin.be16(b, 6);
                t.sampleRate = (int) extended(b, 8);
                t.codec = "AIFF";
                t.lossless = true;
                if (t.sampleRate > 0) t.durationMs = frames * 1000 / t.sampleRate;
                t.bitrate = t.sampleRate * t.channels * t.bitsPerSample / 1000;
            } else if (id.equalsIgnoreCase("id3 ")) {
                Id3.parse(f, p + 8, t, r);
            }
            p += 8 + size + (size & 1);
        }
    }

    /** 80-bit IEEE extended float (AIFF sample rate). */
    private static double extended(byte[] b, int o) {
        int exp = ((Bin.u8(b, o) & 0x7F) << 8) | Bin.u8(b, o + 1);
        long mant = Bin.be64(b, o + 2);
        if (exp == 0 && mant == 0) return 0;
        return (mant >>> 11) * Math.pow(2, exp - 16383 - 52);
    }

    /** APEv2 tag at the end of the file (before an ID3v1 tag if present). */
    static void ape(RandomAccessFile f, Tags t) throws IOException {
        long len = f.length();
        if (len < 64) return;
        for (long end : new long[] {len, len - 128}) {
            if (end < 32) continue;
            byte[] foot = Bin.read(f, end - 32, 32);
            if (!Bin.is(foot, 0, "APETAGEX")) continue;
            long size = Bin.le32(foot, 12);
            long count = Bin.le32(foot, 16);
            if (size < 32 || size > Bin.MAX_BLOCK || end - size < 0) return;
            byte[] b = Bin.read(f, end - size, (int) (size - 32));
            int p = 0;
            for (long i = 0; i < count && p + 8 < b.length; i++) {
                int vlen = (int) Bin.le32(b, p);
                long flags = Bin.le32(b, p + 4);
                int k = p + 8, ke = k;
                while (ke < b.length && b[ke] != 0) ke++;
                if (ke >= b.length || vlen < 0 || ke + 1 + vlen > b.length) return;
                String key = new String(b, k, ke - k, StandardCharsets.ISO_8859_1);
                if (((flags >> 1) & 3) == 0) t.field(key, new String(b, ke + 1, vlen, StandardCharsets.UTF_8));
                p = ke + 1 + vlen;
            }
            return;
        }
    }
}
