package dev.player.huddle.opus;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Reads all tags and pictures from a FLAC file. FLAC and Opus use the same tag format,
 * so every tag (title, artist, lyrics, ...) and the cover art copy over as they are.
 */
public final class FlacTags {
    private FlacTags() { }

    /** "KEY=value" entries plus METADATA_BLOCK_PICTURE entries; empty if not a FLAC file. */
    public static List<String> read(File f) {
        ArrayList<String> out = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (magic[0] == 'I' && magic[1] == 'D' && magic[2] == '3') {      // ID3 block in front: skip it
                byte[] rest = new byte[6];
                in.readFully(rest);
                int size = (rest[2] & 0x7f) << 21 | (rest[3] & 0x7f) << 14 | (rest[4] & 0x7f) << 7 | (rest[5] & 0x7f);
                in.skipBytes(size);
                in.readFully(magic);
            }
            if (magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') return out;
            boolean last = false;
            while (!last) {
                int hdr = in.readInt();
                last = (hdr & 0x80000000) != 0;
                int type = (hdr >>> 24) & 0x7f;
                int len = hdr & 0xffffff;
                if (type == 4 || type == 6) {
                    byte[] b = new byte[len];
                    in.readFully(b);
                    if (type == 4) comments(b, out);
                    else if (len < 4_000_000) out.add("METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(b));
                } else {
                    in.skipBytes(len);
                }
            }
        } catch (IOException ignored) { }
        return out;
    }

    private static void comments(byte[] b, List<String> out) {
        int p = 0;
        int vlen = le32(b, p); p += 4 + vlen;
        int n = le32(b, p); p += 4;
        for (int i = 0; i < n && p + 4 <= b.length; i++) {
            int len = le32(b, p); p += 4;
            if (len < 0 || p + len > b.length) break;
            String c = new String(b, p, len, StandardCharsets.UTF_8);
            p += len;
            String key = c.contains("=") ? c.substring(0, c.indexOf('=')).toUpperCase() : "";
            // Old loudness values do not fit the new file; the player measures again.
            if (key.startsWith("REPLAYGAIN_") || key.equals("ENCODER") || key.equals("ENCODED_BY")) continue;
            out.add(c);
        }
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xff) | (b[p + 1] & 0xff) << 8 | (b[p + 2] & 0xff) << 16 | (b[p + 3] & 0xff) << 24;
    }
}
