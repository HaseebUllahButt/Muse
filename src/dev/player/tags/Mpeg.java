package dev.player.tags;

import java.io.IOException;
import java.io.RandomAccessFile;

/** MPEG audio (MP3/MP2) frame header, Xing/Info and VBRI headers. */
final class Mpeg {
    private Mpeg() {}

    private static final int[][] BITRATES = {
            {32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448}, // V1 L1
            {32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384},    // V1 L2
            {32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},     // V1 L3
            {32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256},    // V2 L1
            {8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160},         // V2 L2/L3
    };
    private static final int[] RATES = {44100, 48000, 32000};

    /** Decoded 4-byte frame header. */
    static final class Header {
        int version;   // 1, 2 or 25 (2.5)
        int layer;     // 1..3
        int bitrate;   // kbps
        int rate;
        int channels;
        int length;    // frame length in bytes
        int samples;   // samples per frame
    }

    static Header header(byte[] b, int i) {
        if (i + 4 > b.length) return null;
        int h = (Bin.u8(b, i) << 24) | (Bin.u8(b, i + 1) << 16) | (Bin.u8(b, i + 2) << 8) | Bin.u8(b, i + 3);
        if ((h & 0xFFE00000) != 0xFFE00000) return null;
        int ver = (h >> 19) & 3, lay = (h >> 17) & 3, br = (h >> 12) & 15, sr = (h >> 10) & 3, pad = (h >> 9) & 1, mode = (h >> 6) & 3;
        if (ver == 1 || lay == 0 || br == 0 || br == 15 || sr == 3) return null;
        Header x = new Header();
        x.version = ver == 3 ? 1 : ver == 2 ? 2 : 25;
        x.layer = 4 - lay;
        int row = x.version == 1 ? x.layer - 1 : (x.layer == 1 ? 3 : 4);
        x.bitrate = BITRATES[row][br - 1];
        x.rate = RATES[sr] / (x.version == 1 ? 1 : x.version == 2 ? 2 : 4);
        x.channels = mode == 3 ? 1 : 2;
        if (x.layer == 1) {
            x.samples = 384;
            x.length = (12 * x.bitrate * 1000 / x.rate + pad) * 4;
        } else {
            x.samples = x.layer == 3 && x.version != 1 ? 576 : 1152;
            x.length = x.samples / 8 * x.bitrate * 1000 / x.rate + pad;
        }
        return x;
    }

    /** Finds the first real frame at or after pos and fills format info. Returns true on success. */
    static boolean parse(RandomAccessFile f, long pos, Tags t) throws IOException {
        long len = f.length();
        byte[] b = Bin.readUpTo(f, pos, 256 * 1024);
        for (int i = 0; i + 4 <= b.length; i++) {
            if (b[i] != (byte) 0xFF) continue;
            Header h = header(b, i);
            if (h == null || h.length < 21) continue;
            // Confirm with the next frame header when we can see it.
            int n = i + h.length;
            if (n + 4 <= b.length) {
                Header h2 = header(b, n);
                if (h2 == null || h2.rate != h.rate || h2.layer != h.layer) continue;
            }
            fill(b, i, h, pos + i, len, t);
            return true;
        }
        return false;
    }

    private static void fill(byte[] b, int i, Header h, long frameStart, long fileLen, Tags t) {
        t.codec = h.layer == 3 ? "MP3" : h.layer == 2 ? "MP2" : "MP1";
        t.sampleRate = h.rate;
        t.channels = h.channels;
        t.bitrate = h.bitrate;
        long audioBytes = fileLen - frameStart;
        if (audioBytes > 128) audioBytes -= 128; // probable ID3v1 / APE footer; small error either way
        int side = h.version == 1 ? (h.channels == 1 ? 17 : 32) : (h.channels == 1 ? 9 : 17);
        int x = i + 4 + side;
        long frames = -1, bytes = -1;
        if (Bin.is(b, x, "Xing") || Bin.is(b, x, "Info")) {
            boolean vbr = Bin.is(b, x, "Xing");
            if (x + 8 <= b.length) {
                long flags = Bin.be32(b, x + 4);
                int p = x + 8;
                if ((flags & 1) != 0 && p + 4 <= b.length) { frames = Bin.be32(b, p); p += 4; }
                if ((flags & 2) != 0 && p + 4 <= b.length) { bytes = Bin.be32(b, p); }
            }
            t.vbr = vbr;
        } else if (Bin.is(b, i + 36, "VBRI") && i + 36 + 18 <= b.length) {
            bytes = Bin.be32(b, i + 36 + 10);
            frames = Bin.be32(b, i + 36 + 14);
            t.vbr = true;
        }
        if (frames > 0) {
            t.durationMs = frames * h.samples * 1000L / h.rate;
            if (t.vbr && t.durationMs > 0) {
                long by = bytes > 0 ? bytes : audioBytes;
                t.bitrate = (int) Math.round(by * 8.0 / t.durationMs);
            }
        } else if (h.bitrate > 0) {
            t.durationMs = audioBytes * 8 / h.bitrate;
        }
    }
}
