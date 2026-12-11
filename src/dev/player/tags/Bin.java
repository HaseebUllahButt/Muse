package dev.player.tags;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Small byte helpers shared by the parsers. */
final class Bin {
    private Bin() {}

    /** Largest single block we will pull into memory (covers can be big; text never is). */
    static final int MAX_BLOCK = 16 << 20;

    static byte[] read(RandomAccessFile f, long pos, int n) throws IOException {
        byte[] b = new byte[n];
        f.seek(pos);
        f.readFully(b);
        return b;
    }

    /** Reads up to n bytes; returns a shorter array near the end of the file. */
    static byte[] readUpTo(RandomAccessFile f, long pos, int n) throws IOException {
        long len = f.length();
        if (pos >= len) return new byte[0];
        int m = (int) Math.min(n, len - pos);
        return read(f, pos, m);
    }

    static int u8(byte[] b, int i) { return b[i] & 0xFF; }
    static int be16(byte[] b, int i) { return (u8(b, i) << 8) | u8(b, i + 1); }
    static int be24(byte[] b, int i) { return (u8(b, i) << 16) | (u8(b, i + 1) << 8) | u8(b, i + 2); }
    static long be32(byte[] b, int i) { return ((long) u8(b, i) << 24) | (u8(b, i + 1) << 16) | (u8(b, i + 2) << 8) | u8(b, i + 3); }
    static long be64(byte[] b, int i) { return (be32(b, i) << 32) | be32(b, i + 4); }
    static int le16(byte[] b, int i) { return u8(b, i) | (u8(b, i + 1) << 8); }
    static long le32(byte[] b, int i) { return u8(b, i) | (u8(b, i + 1) << 8) | (u8(b, i + 2) << 16) | ((long) u8(b, i + 3) << 24); }
    static long le64(byte[] b, int i) { return le32(b, i) | (le32(b, i + 4) << 32); }

    /** 4 x 7-bit "synchsafe" integer used by ID3v2. */
    static int synchsafe(byte[] b, int i) {
        return (u8(b, i) & 0x7F) << 21 | (u8(b, i + 1) & 0x7F) << 14 | (u8(b, i + 2) & 0x7F) << 7 | (u8(b, i + 3) & 0x7F);
    }

    static String ascii(byte[] b, int i, int n) {
        if (i + n > b.length) return "";
        return new String(b, i, n, StandardCharsets.ISO_8859_1);
    }

    static boolean is(byte[] b, int i, String magic) {
        if (i < 0 || i + magic.length() > b.length) return false;
        for (int k = 0; k < magic.length(); k++) if ((b[i + k] & 0xFF) != magic.charAt(k)) return false;
        return true;
    }

    // ---- InputStream helpers (for streamed Vorbis comments) ----

    static void readFully(InputStream in, byte[] b, int off, int n) throws IOException {
        while (n > 0) {
            int r = in.read(b, off, n);
            if (r < 0) throw new EOFException();
            off += r;
            n -= r;
        }
    }

    static long le32(InputStream in) throws IOException {
        byte[] b = new byte[4];
        readFully(in, b, 0, 4);
        return le32(b, 0);
    }

    static void skip(InputStream in, long n) throws IOException {
        byte[] tmp = null;
        while (n > 0) {
            long s = in.skip(n);
            if (s > 0) { n -= s; continue; }
            if (tmp == null) tmp = new byte[8192];
            int r = in.read(tmp, 0, (int) Math.min(tmp.length, n));
            if (r < 0) throw new EOFException();
            n -= r;
        }
    }
}
