package dev.player.tags;

import java.util.Locale;

/**
 * What TagReader found in one audio file: embedded lyrics, ReplayGain and stream format.
 * Plain Java (no Android) so the parsers can be tested on a laptop.
 * Gains and peaks are NaN when missing; numbers are 0 when unknown.
 */
public final class Tags {
    /** Embedded lyrics text (USLT, LYRICS, (c)lyr...). May itself be LRC with timestamps. Null if none. */
    public String lyrics;
    /** Lyrics from an ID3 SYLT frame, already turned into LRC text (with word tags if per-syllable). */
    public String syncedLyrics;

    /** ReplayGain in dB and peak as a 0..1+ ratio. NaN when missing. */
    public float trackGain = Float.NaN, trackPeak = Float.NaN, albumGain = Float.NaN, albumPeak = Float.NaN;

    /** Short codec name, e.g. "FLAC", "MP3", "AAC", "OPUS". Null if unknown. */
    public String codec;
    /** True for lossless codecs (FLAC, ALAC, WAV, AIFF...). */
    public boolean lossless;
    /** Variable bitrate (only known for some formats). */
    public boolean vbr;
    public int sampleRate, bitsPerSample, channels;
    /** Average bitrate in kbps. */
    public int bitrate;
    public long durationMs;

    /** True if any lyrics text was found. */
    public boolean hasLyrics() { return notBlank(syncedLyrics) || notBlank(lyrics); }

    /** True if stream info is good enough for a meta line. */
    public boolean hasFormat() { return codec != null && (sampleRate > 0 || bitrate > 0); }

    /**
     * Ready-made line for the player's meta row, e.g. "FLAC  44.1 kHz  16 bit" or "MP3  320 kbps".
     * Null if the format is unknown.
     */
    public String formatLine() {
        if (codec == null) return null;
        StringBuilder b = new StringBuilder(codec);
        boolean showBits = lossless && bitsPerSample > 0;
        if (lossless || bitrate <= 0) {
            if (sampleRate > 0) b.append("  ").append(khz(sampleRate)).append(" kHz");
            if (showBits) b.append("  ").append(bitsPerSample).append(" bit");
        } else {
            b.append("  ").append(bitrate).append(" kbps");
            // Lossy: only mention the rate when it is unusual.
            if (sampleRate > 0 && sampleRate != 44100 && sampleRate != 48000) b.append("  ").append(khz(sampleRate)).append(" kHz");
        }
        if (channels == 1) b.append("  Mono");
        else if (channels == 6) b.append("  5.1");
        else if (channels == 8) b.append("  7.1");
        else if (channels > 2) b.append("  ").append(channels).append(" ch");
        return b.toString();
    }

    /** 44100 -> "44.1", 48000 -> "48", 22050 -> "22.05". */
    static String khz(int rate) {
        if (rate % 1000 == 0) return String.valueOf(rate / 1000);
        String s = String.format(Locale.ROOT, "%.2f", rate / 1000f);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** Handles one tag field by name (any case) from Vorbis comments, APE, TXXX or MP4 freeform atoms. */
    void field(String key, String value) {
        if (key == null || value == null) return;
        String k = key.trim().toUpperCase(Locale.ROOT);
        switch (k) {
            case "LYRICS": case "UNSYNCEDLYRICS": case "UNSYNCED LYRICS": case "UNSYNCED_LYRICS":
            case "SYNCEDLYRICS": case "SYNCED LYRICS": case "SYNCED_LYRICS": case "LYRICS-ENG": case "USLT":
                if (notBlank(value) && (lyrics == null || value.length() > lyrics.length()
                        || (k.startsWith("SYNCED") && !lyrics.contains("[")))) lyrics = value;
                break;
            case "REPLAYGAIN_TRACK_GAIN": trackGain = gain(value); break;
            case "REPLAYGAIN_TRACK_PEAK": trackPeak = number(value); break;
            case "REPLAYGAIN_ALBUM_GAIN": albumGain = gain(value); break;
            case "REPLAYGAIN_ALBUM_PEAK": albumPeak = number(value); break;
            // Opus: Q7.8 dB relative to -23 LUFS; ReplayGain targets about -18 LUFS, so add 5 dB.
            case "R128_TRACK_GAIN": { float v = number(value); if (!Float.isNaN(v) && Float.isNaN(trackGain)) trackGain = v / 256f + 5f; break; }
            case "R128_ALBUM_GAIN": { float v = number(value); if (!Float.isNaN(v) && Float.isNaN(albumGain)) albumGain = v / 256f + 5f; break; }
            default: break;
        }
    }

    /** "-6.67 dB" -> -6.67. */
    static float gain(String v) { return number(v); }

    /** Parses the leading number of a string, NaN if none. */
    static float number(String v) {
        if (v == null) return Float.NaN;
        String s = v.trim();
        int end = 0;
        while (end < s.length()) {
            char c = s.charAt(end);
            if ((c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' || c == ',') end++;
            else break;
        }
        if (end == 0) return Float.NaN;
        try { return Float.parseFloat(s.substring(0, end).replace(',', '.')); }
        catch (NumberFormatException e) { return Float.NaN; }
    }

    static boolean notBlank(String s) { return s != null && !s.trim().isEmpty(); }

    @Override public String toString() {
        return "Tags{" + formatLine() + ", dur=" + durationMs + ", rg=" + trackGain + "/" + trackPeak + " album "
                + albumGain + "/" + albumPeak + ", lyrics=" + (lyrics == null ? "-" : lyrics.length() + "ch")
                + ", sylt=" + (syncedLyrics == null ? "-" : syncedLyrics.length() + "ch") + "}";
    }
}
