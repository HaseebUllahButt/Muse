package dev.player.lyrics;

import java.util.Collections;
import java.util.List;

/** Parsed lyrics: synced lines with times (and maybe word times), or plain lines. Plain Java. */
public final class LyricsDoc {
    /** One line. For plain lyrics time is -1. */
    public static final class Line {
        /** Start in ms (synced), or -1. */
        public final int time;
        public final String text;
        /** Word starts as char offsets into text, and their times in ms. Null without word timing. */
        public final int[] wordStart, wordTime;
        /** When the line ends (next line's start, or its last word's end). Set by the parser. */
        public int end = Integer.MAX_VALUE;

        public Line(int time, String text, int[] wordStart, int[] wordTime) {
            this.time = time;
            this.text = text;
            this.wordStart = wordStart;
            this.wordTime = wordTime;
        }

        public boolean hasWords() { return wordStart != null && wordStart.length > 0; }

        /** True for an empty line (an instrumental gap in synced lyrics, a paragraph break in plain ones). */
        public boolean isGap() { return isGapText(text); }
    }

    /** Empty, or only music notes / dots (how many sources mark an instrumental break). */
    public static boolean isGapText(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != '\u266A' && c != '\u266B' && c != '\u266C' && c != '\u2026' && c != '.' && c != '*') return false;
        }
        return true;
    }

    public final boolean synced;
    public final List<Line> lines;
    /** True if any line has word timing. */
    public final boolean hasWords;

    public LyricsDoc(boolean synced, List<Line> lines) {
        this.synced = synced;
        this.lines = Collections.unmodifiableList(lines);
        boolean w = false;
        for (Line l : lines) if (l.hasWords()) { w = true; break; }
        this.hasWords = w;
    }

    /** Index of the line playing at pos (the last line that started), or -1 before the first line. */
    public int indexAt(long pos) {
        if (!synced) return -1;
        int lo = 0, hi = lines.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).time <= pos) { ans = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return ans;
    }

    /** All text with line breaks (for copying or tests). */
    public String text() {
        StringBuilder b = new StringBuilder();
        for (Line l : lines) b.append(l.text).append('\n');
        return b.toString();
    }
}
