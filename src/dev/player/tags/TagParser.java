package dev.player.tags;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Reads tags and stream info from one file by looking at its bytes (not its name).
 * Plain Java; TagReader adds caching and the Android MediaExtractor fallback.
 */
public final class TagParser {
    private TagParser() {}

    /** Parses the file. Never throws; returns whatever could be read. */
    public static Tags parse(File file) {
        Tags t = new Tags();
        try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
            parse(f, t);
        } catch (IOException | RuntimeException e) {
            // Broken or unreadable file: keep what we have.
        }
        return t;
    }

    static void parse(RandomAccessFile f, Tags t) throws IOException {
        Id3.Result r = new Id3.Result();
        long len = f.length();
        long pos = 0;
        // ID3v2 tags (sometimes more than one) in front of MP3, FLAC or AAC data.
        for (int i = 0; i < 4; i++) {
            long n = Id3.parse(f, pos, t, r);
            if (n <= 0) break;
            pos += n;
            // Some writers add padding of zeros after the declared size.
            byte[] z = Bin.readUpTo(f, pos, 4096);
            int k = 0;
            while (k < z.length && z[k] == 0) k++;
            if (k < z.length) pos += k;
        }
        byte[] h = Bin.readUpTo(f, pos, 16);
        if (Bin.is(h, 0, "fLaC")) {
            Vorbis.flac(f, pos, t);
        } else if (Bin.is(h, 0, "OggS")) {
            Vorbis.ogg(f, pos, t);
        } else if (Bin.is(h, 4, "ftyp")) {
            Mp4.parse(f, t);
        } else if (Bin.is(h, 0, "RIFF") && Bin.is(h, 8, "WAVE")) {
            Riff.wav(f, t, r);
        } else if (Bin.is(h, 0, "FORM") && (Bin.is(h, 8, "AIFF") || Bin.is(h, 8, "AIFC"))) {
            Riff.aiff(f, t, r);
            if (Bin.is(h, 8, "AIFC")) { t.codec = "AIFF"; }
        } else if (Bin.is(h, 0, "MAC ")) {
            t.codec = "APE";
            t.lossless = true;
        } else if (Bin.is(h, 0, "wvpk")) {
            t.codec = "WV";
            t.lossless = true;
        } else if (len > pos) {
            Mpeg.parse(f, pos, t);
        }
        // APEv2 tags are common on MP3, APE and WavPack files (ReplayGain from mp3gain, foobar2000...).
        if (t.codec == null || "MP3".equals(t.codec) || "APE".equals(t.codec) || "WV".equals(t.codec) || "MP2".equals(t.codec)) {
            Riff.ape(f, t);
        }
        if (r.sylt != null) {
            double unit = 1;
            if (r.syltInFrames) unit = t.sampleRate > 0 ? 1152.0 * 1000 / t.sampleRate : 26.122;
            t.syncedLyrics = Id3.syltToLrc(r.sylt, unit);
        }
    }
}
