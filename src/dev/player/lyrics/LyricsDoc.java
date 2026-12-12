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

        /** For line-only LRC, spread the words within this line. Never shift the next cue. */
        Line forPlayback(int durationMs) {
            if (time < 0 || isGap() || hasWords()) return this;
            int count = 0;
            for (int i = 0; i < text.length(); i++) {
                if (!Character.isWhitespace(text.charAt(i))
                        && (i == 0 || Character.isWhitespace(text.charAt(i - 1)))) count++;
            }
            if (count == 0) return this;
            int[] starts = new int[count], times = new int[count];
            int total = 0;
            for (int i = 0, k = 0; i < text.length();) {
                if (Character.isWhitespace(text.charAt(i))) { i++; continue; }
                int start = i;
                while (i < text.length() && !Character.isWhitespace(text.charAt(i))) i++;
                starts[k] = start;
                times[k++] = total;
                total += 2 + Math.min(8, i - start);
            }
            // Avoid stretching a short phrase across a long instrumental break or outro.
            int until = durationMs > time ? Math.min(end, durationMs) : end;
            int span = Math.min(until - time, 900 + count * 900);
            if (span <= 0) return this;
            for (int k = 0; k < count; k++) times[k] = time + (int) ((long) times[k] * span / total);
            Line result = new Line(time, text, starts, times);
            result.end = time + span;
            return result;
        }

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
