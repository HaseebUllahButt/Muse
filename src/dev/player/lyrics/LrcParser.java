package dev.player.lyrics;

import java.util.ArrayList;
import java.util.List;

/**
 * LRC parser. Handles several timestamps per line, [offset:], [mm:ss], [mm:ss.xx], [mm:ss.xxx],
 * [mm:ss:xx], ignores metadata tags ([ti:], [ar:]...), and reads enhanced word times (&lt;mm:ss.xx&gt;).
 * Text without timestamps becomes plain (unsynced) lines. Plain Java.
 */
public final class LrcParser {
    private LrcParser() {}

    /** Only timed lines can follow playback. */
    static LyricsDoc parseTimed(String text) {
        LyricsDoc doc = parse(text);
        return doc != null && doc.synced ? doc : null;
    }

    /** Parses text. Returns null if there is nothing to show. */
    public static LyricsDoc parse(String text) {
        if (text == null) return null;
        String s = text;
        if (s.startsWith("﻿")) s = s.substring(1);
        s = s.replace("\r\n", "\n").replace('\r', '\n');
        String[] raw = s.split("\n", -1);

        long offset = 0;
        List<Timed> timed = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        int order = 0;
        int untimedText = 0;

        for (String line0 : raw) {
            String line = line0.trim();
            List<Integer> times = new ArrayList<>();
            int p = 0;
            boolean meta = false;
            // Leading [..] tags: timestamps or metadata.
            while (p < line.length() && line.charAt(p) == '[') {
                int close = line.indexOf(']', p);
                if (close < 0) break;
                String tag = line.substring(p + 1, close).trim();
                int t = time(tag);
                if (t >= 0) {
                    times.add(t);
                } else if (isMeta(tag)) {
                    meta = true;
                    int colon = tag.indexOf(':');
                    String key = tag.substring(0, colon).trim().toLowerCase();
                    if (key.equals("offset")) {
                        try { offset = Long.parseLong(tag.substring(colon + 1).trim().replace("+", "")); }
                        catch (NumberFormatException ignored) { }
                    }
                } else {
                    break; // text like "[Chorus]"
                }
                p = close + 1;
            }
            String rest = line.substring(p);
            if (times.isEmpty()) {
                if (meta && rest.trim().isEmpty()) continue;
                String clean = stripWordTags(rest).trim();
                if (p == 0 || !meta) {
                    plain.add(clean);
                    if (!clean.isEmpty()) untimedText++;
                }
                continue;
            }
            // Enhanced word times.
            Words w = words(rest, times.get(0));
            plain.add(w.text);
            for (int t : times) {
                int shift = t - times.get(0);
                int[] wt = null;
                if (w.times != null) {
                    wt = new int[w.times.length];
                    for (int i = 0; i < wt.length; i++) wt[i] = w.times[i] + shift;
                }
                timed.add(new Timed(t, w.text, w.starts, wt, w.end < 0 ? -1 : w.end + shift, order++));
            }
        }

        if (!timed.isEmpty() && timed.size() >= untimedText) return synced(timed, offset);
        return plainDoc(plain);
    }

    // ---------------------------------------------------------------- synced

    private static final class Timed {
        final int time, end, order;
        final String text;
        final int[] starts, times;
        Timed(int time, String text, int[] starts, int[] times, int end, int order) {
            this.time = time; this.text = text; this.starts = starts; this.times = times; this.end = end; this.order = order;
        }
    }

    private static LyricsDoc synced(List<Timed> timed, long offset) {
        timed.sort((a, b) -> a.time != b.time ? Integer.compare(a.time, b.time) : Integer.compare(a.order, b.order));
        List<LyricsDoc.Line> out = new ArrayList<>();
        int[] ends = new int[timed.size()];
        for (int i = 0; i < timed.size(); i++) {
            Timed t = timed.get(i);
            int time = (int) Math.max(0, t.time - offset);
            int[] wt = null;
            if (t.times != null) {
                wt = new int[t.times.length];
                for (int k = 0; k < wt.length; k++) wt[k] = (int) Math.max(0, t.times[k] - offset);
            }
            String text = t.text;
            // Collapse runs of empty lines (gaps) into one.
            boolean gap = LyricsDoc.isGapText(text);
            if (gap && !out.isEmpty() && out.get(out.size() - 1).isGap()) continue;
            if (gap && out.isEmpty() && time == 0) continue;
            out.add(new LyricsDoc.Line(time, text, t.starts, wt));
            ends[out.size() - 1] = t.end < 0 ? -1 : (int) Math.max(0, t.end - offset);
        }
        // Hide the trailing gap but keep its cue so the last word stops before the outro.
        int lastEnd = Integer.MAX_VALUE;
        if (!out.isEmpty() && out.get(out.size() - 1).isGap()) lastEnd = out.remove(out.size() - 1).time;
        if (out.isEmpty()) return null;
        for (int i = 0; i < out.size(); i++) {
            LyricsDoc.Line l = out.get(i);
            int next = i + 1 < out.size() ? out.get(i + 1).time : lastEnd;
            l.end = ends[i] > l.time ? Math.min(ends[i], next) : next;
        }
        return new LyricsDoc(true, out);
    }

    // ---------------------------------------------------------------- plain

    private static LyricsDoc plainDoc(List<String> lines) {
        List<LyricsDoc.Line> out = new ArrayList<>();
        for (String l : lines) {
            boolean gap = l.isEmpty();
            if (gap && (out.isEmpty() || out.get(out.size() - 1).isGap())) continue;
            out.add(new LyricsDoc.Line(-1, l, null, null));
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isGap()) out.remove(out.size() - 1);
        if (out.isEmpty()) return null;
        return new LyricsDoc(false, out);
    }

    // ---------------------------------------------------------------- pieces

    /** Parses "mm:ss", fractions after a dot or colon, and "h:mm:ss.xx". Returns ms or -1. */
    static int time(String tag) {
        int n = tag.length();
        if (n < 3 || n > 14) return -1;
        long[] parts = new long[4];
        int count = 0, fracDigits = 0;
        long cur = 0;
        int digits = 0;
        boolean frac = false;
        for (int i = 0; i <= n; i++) {
            char c = i < n ? tag.charAt(i) : '\0';
            if (c >= '0' && c <= '9') {
                cur = cur * 10 + (c - '0');
                digits++;
                if (digits > 6) return -1;
                continue;
            }
            if (digits == 0) return -1;
            if (count >= 4) return -1;
            fracDigits = digits;
            parts[count++] = cur;
            cur = 0;
            digits = 0;
            if (c == '\0') break;
            if (c == '.' || c == ',') { if (frac) return -1; frac = true; }
            else if (c != ':') return -1;
        }
        long ms;
        if (frac) {
            // last part is the fraction
            long f = parts[count - 1];
            long fms = fracDigits == 1 ? f * 100 : fracDigits == 2 ? f * 10 : fracDigits == 3 ? f : Math.round(f / Math.pow(10, fracDigits - 3));
            if (count == 3) ms = parts[0] * 60000 + parts[1] * 1000 + fms;
            else if (count == 4) ms = parts[0] * 3600000 + parts[1] * 60000 + parts[2] * 1000 + fms;
            else return -1;
            if (parts[count - 2] > 59) return -1;
        } else if (count == 2) {
            if (parts[1] > 59) return -1;
            ms = parts[0] * 60000 + parts[1] * 1000;
        } else if (count == 3) {
            // mm:ss:xx uses centiseconds, mm:ss:xxx uses milliseconds.
            if (parts[1] > 59 || fracDigits > 3) return -1;
            ms = parts[0] * 60000 + parts[1] * 1000 + parts[2] * (fracDigits == 3 ? 1 : 10);
        } else {
            return -1;
        }
        return ms > Integer.MAX_VALUE ? -1 : (int) ms;
    }

    private static boolean isMeta(String tag) {
        int colon = tag.indexOf(':');
        if (colon <= 0 || colon > 12) return false;
        for (int i = 0; i < colon; i++) {
            char c = tag.charAt(i);
            if (!Character.isLetter(c) && c != '#' && c != '_') return false;
        }
        return true;
    }

    private static final class Words {
        String text;
        int[] starts, times;
        int end = -1;
    }

    /** Splits "&lt;00:01.00&gt;Hello &lt;00:01.50&gt;world&lt;00:02.00&gt;" into text and word times. */
    static Words words(String s, int lineTime) {
        Words w = new Words();
        if (s.indexOf('<') < 0) { w.text = s.trim(); return w; }
        StringBuilder text = new StringBuilder();
        List<int[]> marks = new ArrayList<>();
        int pendingTime = lineTime;
        boolean pending = true; // the next visible char starts a timed word
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') {
                int close = s.indexOf('>', i);
                int t = close > 0 ? time(s.substring(i + 1, close).trim()) : -1;
                if (t >= 0) {
                    pendingTime = t;
                    pending = true;
                    i = close;
                    continue;
                }
            }
            if (Character.isWhitespace(c)) {
                if (text.length() > 0) text.append(c);
                continue;
            }
            if (pending) {
                marks.add(new int[] {text.length(), pendingTime});
                pending = false;
            }
            text.append(c);
        }
        if (pending && !marks.isEmpty()) w.end = pendingTime; // a closing time tag
        // Trim trailing spaces.
        int len = text.length();
        while (len > 0 && Character.isWhitespace(text.charAt(len - 1))) len--;
        w.text = text.substring(0, len);
        // Drop marks past the end; merge marks at the same offset (keep the later time).
        List<int[]> keep = new ArrayList<>();
        for (int[] m : marks) {
            if (m[0] >= len) continue;
            if (!keep.isEmpty() && keep.get(keep.size() - 1)[0] == m[0]) keep.set(keep.size() - 1, m);
            else keep.add(m);
        }
        if (keep.size() >= 1 && !(keep.size() == 1 && w.end < 0)) {
            w.starts = new int[keep.size()];
            w.times = new int[keep.size()];
            for (int k = 0; k < keep.size(); k++) { w.starts[k] = keep.get(k)[0]; w.times[k] = keep.get(k)[1]; }
        }
        return w;
    }

    private static String stripWordTags(String s) {
        if (s.indexOf('<') < 0) return s;
        return words(s, 0).text;
    }
}
