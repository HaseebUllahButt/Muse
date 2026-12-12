package dev.player.tags;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Laptop tests for the tag parsers. Plain Java, no framework: run tests/run.sh.
 * Hand-built ID3 samples cover encodings, unsync, extended headers, compression, SYLT and v2.2.
 * ffmpeg-made samples (when ffmpeg exists) cover Ogg Vorbis, Opus, M4A, ALAC, WAV, MP3 VBR.
 * Real files in $SAMPLES (default /tmp/ly/samples) are parsed and printed when present.
 */
public final class TagParserTest {
    static int failures, checks;
    static File tmp;

    public static void main(String[] args) throws Exception {
        tmp = Files.createTempDirectory("tagtest").toFile();
        id3v23Utf16AndTxxx();
        id3v23TagUnsyncExtHeader();
        id3v24FrameUnsyncDliExt();
        id3v24ItunesSizeBug();
        id3v23Compressed();
        id3v22();
        syltLines();
        syltSyllables();
        xingVbr();
        seekVariableFrames();
        apeTag();
        ffmpegSamples();
        realFiles(System.getenv().getOrDefault("SAMPLES", "/tmp/ly/samples"));
        System.out.println((failures == 0 ? "OK " : "FAILED ") + (checks - failures) + "/" + checks + " checks");
        if (failures > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- ID3 builders

    static byte[] synchsafe(int v) { return new byte[] {(byte) (v >> 21 & 0x7F), (byte) (v >> 14 & 0x7F), (byte) (v >> 7 & 0x7F), (byte) (v & 0x7F)}; }
    static byte[] be32(long v) { return new byte[] {(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}; }

    static byte[] frame(int ver, String id, byte[] body, int flags) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(id.getBytes(StandardCharsets.ISO_8859_1));
        if (ver == 2) { o.write(body.length >> 16); o.write(body.length >> 8); o.write(body.length); }
        else o.writeBytes(ver == 4 ? synchsafe(body.length) : be32(body.length));
        if (ver != 2) { o.write(flags >> 8); o.write(flags); }
        o.writeBytes(body);
        return o.toByteArray();
    }

    static byte[] tag(int ver, int flags, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] {'I', 'D', '3', (byte) ver, 0, (byte) flags});
        o.writeBytes(synchsafe(body.length));
        o.writeBytes(body);
        return o.toByteArray();
    }

    static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.writeBytes(p);
        return o.toByteArray();
    }

    static byte[] str(String s, int enc, boolean term) {
        byte[] b;
        switch (enc) {
            case 1: b = cat(new byte[] {(byte) 0xFF, (byte) 0xFE}, s.getBytes(StandardCharsets.UTF_16LE)); break;
            case 2: b = s.getBytes(StandardCharsets.UTF_16BE); break;
            case 3: b = s.getBytes(StandardCharsets.UTF_8); break;
            default: b = s.getBytes(StandardCharsets.ISO_8859_1);
        }
        if (!term) return b;
        return cat(b, enc == 1 || enc == 2 ? new byte[2] : new byte[1]);
    }

    static byte[] uslt(int enc, String desc, String text) {
        return cat(new byte[] {(byte) enc, 'e', 'n', 'g'}, str(desc, enc, true), str(text, enc, false));
    }

    static byte[] txxx(int enc, String desc, String value) {
        return cat(new byte[] {(byte) enc}, str(desc, enc, true), str(value, enc, false));
    }

    /** Some valid MPEG1 Layer III 128 kbps 44.1 kHz stereo frames (417 bytes each). */
    static byte[] mp3Frames(int n, byte[] firstPayload) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            byte[] f = new byte[417];
            f[0] = (byte) 0xFF; f[1] = (byte) 0xFB; f[2] = (byte) 0x90; f[3] = (byte) 0x00;
            if (i == 0 && firstPayload != null) System.arraycopy(firstPayload, 0, f, 4, Math.min(firstPayload.length, 413));
            o.writeBytes(f);
        }
        return o.toByteArray();
    }

    static Tags parse(String name, byte[] data) throws IOException {
        File f = new File(tmp, name);
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
        return TagParser.parse(f);
    }

    static final String LYR = "Line one ÿ é ü\nSecond — line ✓\n";

    // ---------------------------------------------------------------- ID3 cases

    static void id3v23Utf16AndTxxx() throws IOException {
        byte[] body = cat(
                frame(3, "TIT2", cat(new byte[] {0}, "Title".getBytes()), 0),
                frame(3, "USLT", uslt(1, "desc", LYR), 0),
                frame(3, "TXXX", txxx(0, "REPLAYGAIN_TRACK_GAIN", "-6.50 dB"), 0),
                frame(3, "TXXX", txxx(1, "replaygain_track_peak", "0.988"), 0),
                frame(3, "TXXX", txxx(3, "REPLAYGAIN_ALBUM_GAIN", "+1.25 dB"), 0),
                new byte[64]); // padding
        Tags t = parse("v23.mp3", cat(tag(3, 0, body), mp3Frames(20, null)));
        eq("v2.3 utf16 USLT", LYR, t.lyrics);
        eqf("v2.3 track gain", -6.5f, t.trackGain);
        eqf("v2.3 track peak (utf16 desc)", 0.988f, t.trackPeak);
        eqf("v2.3 album gain (utf8)", 1.25f, t.albumGain);
        eq("v2.3 mp3 line", "MP3  128 kbps", t.formatLine());
    }

    static void id3v23TagUnsyncExtHeader() throws IOException {
        // Extended header (v2.3: size excludes itself) then a UTF-16 USLT whose BOM contains 0xFF.
        byte[] ext = cat(be32(6), new byte[] {0, 0}, be32(0));
        byte[] frames = cat(frame(3, "USLT", uslt(1, "", LYR), 0), frame(3, "TXXX", txxx(0, "REPLAYGAIN_TRACK_GAIN", "-3 dB"), 0));
        byte[] clear = cat(ext, frames);
        // Unsynchronise: insert 0x00 after every 0xFF.
        ByteArrayOutputStream u = new ByteArrayOutputStream();
        for (byte b : clear) { u.write(b); if ((b & 0xFF) == 0xFF) u.write(0); }
        Tags t = parse("v23unsync.mp3", cat(tag(3, 0x80 | 0x40, u.toByteArray()), mp3Frames(5, null)));
        eq("v2.3 tag unsync + ext header", LYR, t.lyrics);
        eqf("v2.3 unsync TXXX", -3f, t.trackGain);
    }

    static void id3v24FrameUnsyncDliExt() throws IOException {
        // v2.4 extended header: synchsafe size including itself (6 bytes min), flag bytes.
        byte[] ext = cat(synchsafe(6), new byte[] {1, 0});
        String longText = LYR.repeat(20); // > 127 bytes so synchsafe matters
        byte[] usltBody = uslt(1, "", longText);
        ByteArrayOutputStream u = new ByteArrayOutputStream();
        for (byte b : usltBody) { u.write(b); if ((b & 0xFF) == 0xFF) u.write(0); }
        byte[] unsynced = u.toByteArray();
        byte[] withDli = cat(synchsafe(usltBody.length), unsynced);
        byte[] body = cat(ext, frame(4, "USLT", withDli, 0x0002 | 0x0001),
                frame(4, "TXXX", txxx(3, "REPLAYGAIN_ALBUM_PEAK", "1.000"), 0));
        Tags t = parse("v24.mp3", cat(tag(4, 0x40, body), mp3Frames(5, null)));
        eq("v2.4 frame unsync + DLI + ext", longText, t.lyrics);
        eqf("v2.4 album peak", 1f, t.albumPeak);
    }

    static void id3v24ItunesSizeBug() throws IOException {
        String text = "x".repeat(300);
        byte[] body = uslt(3, "", text);
        // Write the frame size as a plain 32-bit number (the iTunes bug).
        byte[] fr = cat("USLT".getBytes(), be32(body.length), new byte[2], body);
        byte[] after = frame(4, "TXXX", txxx(3, "REPLAYGAIN_TRACK_GAIN", "-1 dB"), 0);
        Tags t = parse("v24bug.mp3", cat(tag(4, 0, cat(fr, after)), mp3Frames(5, null)));
        eq("v2.4 itunes size bug lyrics", text, t.lyrics);
        eqf("v2.4 itunes size bug next frame", -1f, t.trackGain);
    }

    static void id3v23Compressed() throws IOException {
        byte[] plain = uslt(3, "", LYR);
        Deflater d = new Deflater();
        d.setInput(plain);
        d.finish();
        byte[] buf = new byte[4096];
        int n = d.deflate(buf);
        byte[] z = new byte[n];
        System.arraycopy(buf, 0, z, 0, n);
        byte[] body = frame(3, "USLT", cat(be32(plain.length), z), 0x0080);
        Tags t = parse("v23z.mp3", cat(tag(3, 0, body), mp3Frames(5, null)));
        eq("v2.3 compressed USLT", LYR, t.lyrics);
    }

    static void id3v22() throws IOException {
        byte[] body = cat(frame(2, "ULT", uslt(0, "", "Old school lyrics"), 0),
                frame(2, "TXX", txxx(0, "REPLAYGAIN_TRACK_GAIN", "2.5 dB"), 0));
        Tags t = parse("v22.mp3", cat(tag(2, 0, body), mp3Frames(5, null)));
        eq("v2.2 ULT", "Old school lyrics", t.lyrics);
        eqf("v2.2 TXX", 2.5f, t.trackGain);
    }

    static byte[] sylt(int enc, int fmt, String[] texts, int[] times) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] {(byte) enc, 'e', 'n', 'g', (byte) fmt, 1});
        o.writeBytes(str("", enc, true));
        for (int i = 0; i < texts.length; i++) {
            o.writeBytes(str(texts[i], enc, true));
            o.writeBytes(be32(times[i]));
        }
        return o.toByteArray();
    }

    static void syltLines() throws IOException {
        byte[] s = sylt(3, 2, new String[] {"First line", "Second line", ""}, new int[] {1000, 3500, 61234});
        Tags t = parse("sylt.mp3", cat(tag(4, 0, frame(4, "SYLT", s, 0)), mp3Frames(5, null)));
        eq("SYLT lines -> LRC", "[00:01.000]First line\n[00:03.500]Second line\n[01:01.234]\n", t.syncedLyrics);
    }

    static void syltSyllables() throws IOException {
        byte[] s = sylt(1, 2, new String[] {"\nHel", "lo ", "world", "\nNext ", "one"}, new int[] {1000, 1200, 1500, 4000, 4300});
        Tags t = parse("sylt2.mp3", cat(tag(3, 0, frame(3, "SYLT", s, 0)), mp3Frames(5, null)));
        eq("SYLT syllables -> enhanced LRC",
                "[00:01.000]<00:01.000>Hel<00:01.200>lo <00:01.500>world\n[00:04.000]<00:04.000>Next <00:04.300>one\n",
                t.syncedLyrics);
    }

    static void seekVariableFrames() throws IOException {
        File song = new File(tmp, "seek.mp3");
        byte[] first = java.util.Arrays.copyOf(be32(0xfffb9000L), 417); // 128 kbps
        byte[] second = java.util.Arrays.copyOf(be32(0xfffbb200L), 627); // 192 kbps plus padding
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(song, "rw")) {
            f.write(new byte[137]);
            f.write(first);
            f.write(second);
            f.write(first);
            eq("seek past tags and two different frame sizes", 1181L,
                    Mp3Seek.offset(f.getChannel(), first, 44100, 2));
            eq("reject a missing frame", -1L, Mp3Seek.offset(f.getChannel(), first, 44100, 4));
        }
    }

    static void xingVbr() throws IOException {
        // Xing header in the first frame: 1000 frames, 2,000,000 bytes -> 26.1 s, ~612 kbps (silly but checkable).
        byte[] x = new byte[32 + 16];
        byte[] xing = cat("Xing".getBytes(), be32(3), be32(1000), be32(2_000_000));
        System.arraycopy(xing, 0, x, 32, xing.length);
        Tags t = parse("xing.mp3", mp3Frames(10, x));
        check("xing vbr flag", t.vbr);
        eq("xing duration", 26122L, t.durationMs);
        eq("xing bitrate", 613, t.bitrate);
    }

    static void apeTag() throws IOException {
        byte[] item = cat(le32(5), le32(0), "REPLAYGAIN_TRACK_GAIN".getBytes(), new byte[1], "-7 dB".getBytes());
        byte[] footer = cat("APETAGEX".getBytes(), le32(2000), le32(item.length + 32), le32(1), le32(0), new byte[8]);
        Tags t = parse("ape.mp3", cat(mp3Frames(5, null), item, footer));
        eqf("APEv2 replaygain", -7f, t.trackGain);
    }

    static byte[] le32(long v) { return new byte[] {(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)}; }

    // ---------------------------------------------------------------- ffmpeg-made samples

    static void ffmpegSamples() throws Exception {
        if (!ffmpeg("-f", "lavfi", "-i", "sine=f=440:d=1", "-y", "-loglevel", "error", new File(tmp, "probe.wav").getPath())) {
            System.out.println("(ffmpeg missing: skipping generated samples)");
            return;
        }
        String lrc = "[00:00.50]Hello\n[00:01.20]World";
        String[][] cases = {
                // name, codec args, expected line prefix
                {"v.ogg", "-c:a libvorbis -b:a 128k", "VORBIS  "},
                {"o.opus", "-c:a libopus -b:a 96k", "OPUS  "},
                {"a.m4a", "-c:a aac -b:a 192k", "AAC  "},
                {"al.m4a", "-c:a alac -sample_fmt s16p", "ALAC  44.1 kHz  16 bit"},
                {"f.flac", "-c:a flac -sample_fmt s32 -ar 96000", "FLAC  96 kHz  24 bit"},
                {"w.wav", "-c:a pcm_s24le -ar 48000", "WAV  48 kHz  24 bit"},
                {"m.mp3", "-c:a libmp3lame -q:a 2 -id3v2_version 3", "MP3  "},
                {"m24.mp3", "-c:a libmp3lame -b:a 320k -id3v2_version 4", "MP3  320 kbps"},
                {"mono.mp3", "-c:a libmp3lame -b:a 64k -ac 1", "MP3  64 kbps  Mono"},
        };
        for (String[] c : cases) {
            File out = new File(tmp, c[0]);
            List<String> cmd = new ArrayList<>(List.of("-f", "lavfi", "-i", "sine=f=440:d=20:sample_rate=44100", "-ac", "2", "-y", "-loglevel", "error"));
            cmd.addAll(List.of(c[1].split(" ")));
            if (c[0].endsWith(".m4a")) cmd.addAll(List.of("-movflags", "+use_metadata_tags"));
            cmd.addAll(List.of("-metadata", "lyrics=" + lrc, "-metadata", "REPLAYGAIN_TRACK_GAIN=-4.20 dB", out.getPath()));
            if (!ffmpeg(cmd.toArray(new String[0]))) { fail(c[0] + ": ffmpeg failed"); continue; }
            Tags t = TagParser.parse(out);
            String line = t.formatLine();
            check(c[0] + " format '" + line + "' starts with '" + c[2] + "'", line != null && line.startsWith(c[2]));
            check(c[0] + " duration ~20 s (" + t.durationMs + ")", Math.abs(t.durationMs - 20000) < 200);
            if (!c[0].endsWith(".wav")) {
                eq(c[0] + " lyrics", lrc, t.lyrics);
                eqf(c[0] + " replaygain", -4.2f, t.trackGain);
            }
        }
    }

    static boolean ffmpeg(String... args) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("ffmpeg");
            cmd.addAll(List.of(args));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes());
            int code = p.waitFor();
            if (code != 0) System.out.println(out);
            return code == 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- real files

    static void realFiles(String dir) {
        File[] files = new File(dir).listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            if (f.getName().endsWith(".lrc")) continue;
            long t0 = System.nanoTime();
            Tags t = TagParser.parse(f);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("  real: " + f.getName() + " -> " + t.formatLine() + "  dur " + t.durationMs / 1000 + "s  rg "
                    + t.trackGain + "  lyrics " + (t.lyrics == null ? "-" : t.lyrics.length() + " ch") + "  (" + ms + " ms)");
            check(f.getName() + " has format", t.formatLine() != null);
        }
    }

    // ---------------------------------------------------------------- tiny asserts

    static void check(String what, boolean ok) {
        checks++;
        if (!ok) fail(what);
    }

    static void fail(String what) {
        failures++;
        System.out.println("FAIL: " + what);
    }

    static void eq(String what, Object want, Object got) {
        checks++;
        if (want == null ? got != null : !want.equals(got)) fail(what + "\n   want: " + show(want) + "\n   got:  " + show(got));
    }

    static void eqf(String what, float want, float got) {
        checks++;
        if (Float.isNaN(got) || Math.abs(want - got) > 1e-3) fail(what + " want " + want + " got " + got);
    }

    static String show(Object o) { return o == null ? "null" : o.toString().replace("\n", "\\n"); }
}
