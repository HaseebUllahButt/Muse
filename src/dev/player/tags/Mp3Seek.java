package dev.player.tags;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** Locate a compressed frame without decoding or making an Android call for every frame. */
public final class Mp3Seek {
    private Mp3Seek() {}

    public static long offset(FileChannel file, byte[] first, int rate, long frames) throws IOException {
        long length = file.size();
        if (length > Integer.MAX_VALUE || first.length < 4 || first.length > length) return -1;
        ByteBuffer data = file.map(FileChannel.MapMode.READ_ONLY, 0, length);
        // Android may omit a Xing header. Match the first frame its extractor actually returns.
        int p = 0;
        int limit = (int) Math.min(32 * 1024 * 1024, length - first.length);
        search: for (; p <= limit; p++) {
            if (data.get(p) != first[0]) continue;
            for (int j = 1; j < first.length; j++) if (data.get(p + j) != first[j]) continue search;
            break;
        }
        if (p > limit) return -1;
        byte[] header = new byte[4];
        for (long i = 0; i < frames; i++) {
            if (p > length - 4) return -1;
            data.position(p);
            data.get(header);
            Mpeg.Header h = Mpeg.header(header, 0);
            if (h == null || h.layer != 3 || h.rate != rate || h.length > length - p) return -1;
            p += h.length;
        }
        return p;
    }
}
