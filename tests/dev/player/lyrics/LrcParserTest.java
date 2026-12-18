package dev.player.lyrics;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Laptop tests for LrcParser. Plain Java: run tests/run.sh. */
public final class LrcParserTest {
    static int failures, checks;

    public static void main(String[] args) throws Exception {
        timeFormats();
        multiTimesAndSort();
        offsetTag();
        metadataIgnored();
        enhancedWords();
        playbackTiming();
        plainText();
        gapsCollapsed();
        indexAt();
        brackets();
        musicNoteGaps();
        realLrcFiles(System.getenv().getOrDefault("SAMPLES", "/tmp/ly/samples"));
        System.out.println((failures == 0 ? "OK " : "FAILED ") + (checks - failures) + "/" + checks + " checks");
        if (failures > 0) System.exit(1);
    }

    static void timeFormats() {
        eq("mm:ss", 83000, LrcParser.time("01:23"));
        eq("mm:ss.x", 83500, LrcParser.time("01:23.5"));
        eq("mm:ss.xx", 83450, LrcParser.time("01:23.45"));
        eq("mm:ss.xxx", 83456, LrcParser.time("01:23.456"));
        eq("mm:ss:xx", 83450, LrcParser.time("01:23:45"));
        eq("mm:ss:xxx", 83456, LrcParser.time("01:23:456"));
        eq("leading zero ms", 83008, LrcParser.time("01:23:008"));
        eq("m:ss.xx", 3450, LrcParser.time("0:03.45"));
        eq("h:mm:ss.xx", 3723450, LrcParser.time("1:02:03.45"));
        eq("long minutes", 6000000, LrcParser.time("100:00.00"));
        eq("bad seconds", -1, LrcParser.time("01:75.00"));
        eq("text", -1, LrcParser.time("ar:Joji"));
        eq("words", -1, LrcParser.time("Chorus"));
    }

    static void multiTimesAndSort() {
        LyricsDoc d = LrcParser.parse("[00:10.00][00:30.00]Chorus\n[00:20.00]Verse\n");
        check("synced", d.synced);
        eq("3 lines", 3, d.lines.size());
        eq("order 1", "Chorus", d.lines.get(0).text);
        eq("order 2", "Verse", d.lines.get(1).text);
        eq("order 3 time", 30000, d.lines.get(2).time);
        eq("line end = next start", 20000, d.lines.get(0).end);
    }

    static void offsetTag() {
        LyricsDoc d = LrcParser.parse("[offset:+500]\n[00:10.00]A\n[00:20.00]B");
        eq("positive offset shows lines earlier", 9500, d.lines.get(0).time);
        d = LrcParser.parse("[offset:-250]\n[00:10.00]A");
        eq("negative offset", 10250, d.lines.get(0).time);
    }

    static void metadataIgnored() {
        LyricsDoc d = LrcParser.parse("[ti:Song]\n[ar:Someone]\n[al:Album]\n[by:me]\n[length: 03:20]\n[re:tool]\n[ve:1.0]\n[00:01.00]Only line");
        eq("one line", 1, d.lines.size());
        eq("text", "Only line", d.lines.get(0).text);
    }

    static void enhancedWords() {
        LyricsDoc d = LrcParser.parse("[00:01.00]<00:01.00>Hello <00:01.50>big <00:02.00>world<00:03.00>\n[00:05.00]Next");
        LyricsDoc.Line l = d.lines.get(0);
        eq("text without tags", "Hello big world", l.text);
        check("has words", l.hasWords() && d.hasWords);
        eq("word count", 3, l.wordStart.length);
        eq("word 2 start", 6, l.wordStart[1]);
        eq("word 3 start", 10, l.wordStart[2]);
        eq("word 3 time", 2000, l.wordTime[2]);
        eq("line end from closing tag", 3000, l.end);
        check("plain next line", !d.lines.get(1).hasWords());
        // Words without a leading tag start at the line time.
        d = LrcParser.parse("[00:04.00]So <00:04.50>far");
        eq("implicit first word", 4000, d.lines.get(0).wordTime[0]);
        eq("implicit text", "So far", d.lines.get(0).text);
        // Syllables inside a word.
        d = LrcParser.parse("[00:01.00]<00:01.00>Hel<00:01.20>lo");
        eq("syllable offset", 3, d.lines.get(0).wordStart[1]);
        // Offset applies to words too.
        d = LrcParser.parse("[offset:1000]\n[00:05.00]<00:05.00>a <00:06.00>b");
        eq("word offset", 5000, d.lines.get(0).wordTime[1]);
    }

    static void playbackTiming() {
        check("ignore plain lyrics for playback", LrcParser.parseTimed("One two") == null);
        check("ignore metadata without timing", LrcParser.parseTimed("[ar:Artist]\nWords") == null);
        LyricsDoc d = LrcParser.parseTimed("[00:01]One  two three\n[00:04]♪\n[00:20]Last line");
        LyricsDoc.Line first = d.lines.get(0).forPlayback(22000);
        eq("first word follows line cue", 1000, first.wordTime[0]);
        eq("second word after spaces", 5, first.wordStart[1]);
        check("words progress inside line", first.wordTime[0] < first.wordTime[1]
                && first.wordTime[1] < first.wordTime[2] && first.wordTime[2] < first.end);
        eq("stop at gap", 4000, first.end);
        check("no words in gap", !d.lines.get(1).forPlayback(22000).hasWords());
        eq("final phrase ends with track", 22000, d.lines.get(2).forPlayback(22000).end);
        check("original timing unchanged", !d.lines.get(0).hasWords());
        LyricsDoc.Line exact = LrcParser.parse("[00:01]One <00:01.75>two<00:02>").lines.get(0);
        check("use supplied word timing", exact.forPlayback(3000) == exact);
        check("no invented line cues", !LrcParser.parse("One two").lines.get(0).forPlayback(3000).hasWords());
        check("finish before long break", LrcParser.parse("[00:01]Hey\n[00:30]End")
                .lines.get(0).forPlayback(40000).end < 30000);
    }

    static void plainText() {
        LyricsDoc d = LrcParser.parse("First line\nSecond line\n\n\n\nAfter gap\n");
        check("not synced", !d.synced);
        eq("4 lines (one gap)", 4, d.lines.size());
        check("gap", d.lines.get(2).isGap());
        eq("indexAt plain", -1, d.indexAt(5000));
        check("null for blank", LrcParser.parse("  \n\n") == null);
        check("null for only tags", LrcParser.parse("[ar:x]\n[ti:y]") == null);
    }

    static void gapsCollapsed() {
        LyricsDoc d = LrcParser.parse("[00:01.00]A\n[00:05.00]\n[00:06.00]\n[00:09.00]B\n[00:20.00]\n");
        eq("A, gap, B", 3, d.lines.size());
        check("middle is gap", d.lines.get(1).isGap());
        eq("trailing gap dropped", "B", d.lines.get(2).text);
        eq("last line ends at trailing cue", 20000, d.lines.get(2).end);
    }

    static void indexAt() {
        LyricsDoc d = LrcParser.parse("[00:10.00]A\n[00:20.00]B\n[00:30.00]C");
        eq("before", -1, d.indexAt(9999));
        eq("at", 0, d.indexAt(10000));
        eq("mid", 1, d.indexAt(25000));
        eq("after", 2, d.indexAt(999999));
    }

    static void brackets() {
        LyricsDoc d = LrcParser.parse("[00:01.00][Chorus] la la\n[00:02.00]x");
        eq("bracket text kept", "[Chorus] la la", d.lines.get(0).text);
        d = LrcParser.parse("﻿[00:01.00]bom\r\n[00:02.00]crlf\r[00:03.00]cr");
        eq("bom/crlf", 3, d.lines.size());
        eq("bom text", "bom", d.lines.get(0).text);
    }

    static void musicNoteGaps() {
        LyricsDoc d = LrcParser.parse("[00:01.00]A\n[00:05.00]\u266A\n[00:09.00]B\n[00:12.00]...\n[00:15.00]C");
        eq("note and dots are gaps", 5, d.lines.size());
        check("note gap", d.lines.get(1).isGap());
        check("dots gap", d.lines.get(3).isGap());
        check("text not gap", !d.lines.get(4).isGap());
    }

    static void realLrcFiles(String dir) throws Exception {
        File[] files = new File(dir).listFiles((f, n) -> n.endsWith(".lrc"));
        if (files == null) return;
        for (File f : files) {
            LyricsDoc d = LrcParser.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            check(f.getName() + " parses synced", d != null && d.synced && d.lines.size() > 3);
            if (d != null) System.out.println("  real: " + f.getName() + " -> " + d.lines.size() + " lines, first '"
                    + d.lines.get(0).text + "' @" + d.lines.get(0).time);
        }
    }

    static void check(String what, boolean ok) {
        checks++;
        if (!ok) { failures++; System.out.println("FAIL: " + what); }
    }

    static void eq(String what, Object want, Object got) {
        checks++;
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL: " + what + "  want " + want + "  got " + got);
        }
    }
}
