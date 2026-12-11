package dev.player.huddle.opus;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Writes Opus packets into an .opus (Ogg) file, with tags, cover art and lyrics in OpusTags. */
public final class OggOpusWriter {
    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int k = 0; k < 8; k++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04c11db7 : r << 1;
            CRC[i] = r;
        }
    }

    private final OutputStream out;
    private final int serial = (int) (Math.random() * Integer.MAX_VALUE);
    private int seq;
    private final ByteArrayOutputStream pageData = new ByteArrayOutputStream();
    private final ByteArrayOutputStream lacing = new ByteArrayOutputStream();
    private long granule;
    private final int preSkip;

    /** head = the 19-byte OpusHead; comments = "KEY=value" entries (METADATA_BLOCK_PICTURE allowed). */
    public OggOpusWriter(OutputStream out, byte[] head, List<String> comments) throws IOException {
        this.out = out;
        preSkip = (head[10] & 0xff) | (head[11] & 0xff) << 8;
        writePacketPage(head, 0, 0x02);            // first page: start of stream
        writePacketPage(tags(comments), 0, 0);
        granule = 0;
    }

    public int preSkip() { return preSkip; }

    /** Adds one audio packet; granuleAfter = total 48 kHz samples (with pre-skip) after it. */
    public void add(byte[] packet, int len, long granuleAfter) throws IOException {
        int segs = len / 255 + 1;
        if (lacing.size() + segs > 255 || pageData.size() > 8000) flushPage(0);
        for (int n = len; ; n -= 255) {
            lacing.write(Math.min(n, 255));
            if (n < 255) break;
        }
        pageData.write(packet, 0, len);
        granule = granuleAfter;
    }

    /** Ends the stream; finalGranule trims the padding at the end. */
    public void finish(long finalGranule) throws IOException {
        granule = finalGranule;
        flushPage(0x04);
        out.flush();
    }

    private void flushPage(int type) throws IOException {
        if (lacing.size() == 0 && type == 0) return;
        page(type, granule, lacing.toByteArray(), pageData.toByteArray());
        lacing.reset();
        pageData.reset();
    }

    /** Writes a whole packet, spread over as many pages as needed (big cover art). */
    private void writePacketPage(byte[] p, long gran, int firstType) throws IOException {
        int off = 0;
        boolean first = true;
        while (true) {
            ByteArrayOutputStream lac = new ByteArrayOutputStream();
            int start = off, segs = 0;
            boolean done = false;
            while (segs < 255) {
                int n = Math.min(255, p.length - off);
                lac.write(n);
                off += n;
                segs++;
                if (n < 255) { done = true; break; }
            }
            byte[] data = new byte[off - start];
            System.arraycopy(p, start, data, 0, data.length);
            int type = (first ? firstType : 0x01);
            page(type, done ? gran : -1, lac.toByteArray(), data);
            first = false;
            if (done) return;
        }
    }

    private void page(int type, long gran, byte[] lac, byte[] data) throws IOException {
        byte[] h = new byte[27 + lac.length];
        h[0] = 'O'; h[1] = 'g'; h[2] = 'g'; h[3] = 'S';
        h[5] = (byte) type;
        for (int i = 0; i < 8; i++) h[6 + i] = (byte) (gran >>> (8 * i));
        le32(h, 14, serial);
        le32(h, 18, seq++);
        h[26] = (byte) lac.length;
        System.arraycopy(lac, 0, h, 27, lac.length);
        int crc = 0;
        for (byte b : h) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ b) & 0xff];
        for (byte b : data) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ b) & 0xff];
        le32(h, 22, crc);
        out.write(h);
        out.write(data);
    }

    private static byte[] tags(List<String> comments) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write('O'); b.write('p'); b.write('u'); b.write('s'); b.write('T'); b.write('a'); b.write('g'); b.write('s');
        byte[] vendor = "Huddle".getBytes(StandardCharsets.UTF_8);
        writeLen(b, vendor.length);
        b.write(vendor, 0, vendor.length);
        writeLen(b, comments.size());
        for (String c : comments) {
            byte[] x = c.getBytes(StandardCharsets.UTF_8);
            writeLen(b, x.length);
            b.write(x, 0, x.length);
        }
        return b.toByteArray();
    }

    private static void writeLen(ByteArrayOutputStream b, int v) {
        b.write(v); b.write(v >>> 8); b.write(v >>> 16); b.write(v >>> 24);
    }

    private static void le32(byte[] a, int off, int v) {
        a[off] = (byte) v; a[off + 1] = (byte) (v >>> 8); a[off + 2] = (byte) (v >>> 16); a[off + 3] = (byte) (v >>> 24);
    }

    /** Samples (48 kHz) in one Opus packet, from its first byte (RFC 6716, section 3.1). */
    public static int samplesIn(byte[] p, int len) {
        if (len < 1) return 0;
        int toc = p[0] & 0xff;
        int cfg = toc >> 3;
        int frame;
        if (cfg < 12) frame = new int[] { 480, 960, 1920, 2880 }[cfg & 3];          // SILK
        else if (cfg < 16) frame = (cfg & 1) == 0 ? 480 : 960;                       // hybrid
        else frame = new int[] { 120, 240, 480, 960 }[cfg & 3];                      // CELT
        int count;
        switch (toc & 3) {
            case 0: count = 1; break;
            case 3: count = len > 1 ? p[1] & 0x3f : 0; break;
            default: count = 2;
        }
        return frame * count;
    }

    /** OpusHead for these settings. */
    public static byte[] head(int channels, int preSkip, int inputRate) {
        byte[] h = new byte[19];
        byte[] magic = "OpusHead".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, h, 0, 8);
        h[8] = 1;
        h[9] = (byte) channels;
        h[10] = (byte) preSkip; h[11] = (byte) (preSkip >>> 8);
        le32(h, 12, inputRate);
        return h;
    }
}
