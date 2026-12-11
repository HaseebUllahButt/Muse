package dev.player.audio;

/**
 * Pure colour maths used by {@link ColorExtractor}. No Android classes here, so it can be
 * tested on a normal JVM. Colours are packed ARGB ints (0xAARRGGBB).
 */
public final class ColorMath {
    private ColorMath() {}

    public static final int WHITE = 0xFFFFFFFF;
    /** Neutral dark grey used when there is no art. */
    public static final int FALLBACK_BACKGROUND = 0xFF1E1F22;
    /** Soft blue accent used when there is no art (or the art has no colour). */
    public static final int FALLBACK_ACCENT = 0xFF7AA7FF;

    /** WCAG AA contrast for normal text. */
    public static final double MIN_TEXT_CONTRAST = 4.5;
    /** Primary text aims higher so the secondary text has room. */
    static final double PRIMARY_CONTRAST = 7.0;
    /** The unplayed part of the waveform should be visible but quiet. */
    static final double UNPLAYED_CONTRAST = 1.8;

    private static final int BUCKETS = 4096; // 4-4-4 RGB histogram
    private static final float NEUTRAL_CHROMA = 0.08f;

    // ---------------------------------------------------------------- basics

    public static int alpha(int c) { return c >>> 24; }
    public static int red(int c) { return (c >> 16) & 0xFF; }
    public static int green(int c) { return (c >> 8) & 0xFF; }
    public static int blue(int c) { return c & 0xFF; }

    public static int argb(int a, int r, int g, int b) {
        return (clamp255(a) << 24) | (clamp255(r) << 16) | (clamp255(g) << 8) | clamp255(b);
    }

    public static int opaque(int c) { return c | 0xFF000000; }

    /** Linear blend from {@code from} (t=0) to {@code to} (t=1), per channel including alpha. */
    public static int blend(int from, int to, float t) {
        if (!(t > 0f)) t = 0f; // also catches NaN
        if (t > 1f) t = 1f;
        return argb(lerp(alpha(from), alpha(to), t), lerp(red(from), red(to), t),
                lerp(green(from), green(to), t), lerp(blue(from), blue(to), t));
    }

    /** WCAG relative luminance, 0 (black) .. 1 (white). Alpha is ignored. */
    public static double luminance(int c) {
        return 0.2126 * linear(red(c)) + 0.7152 * linear(green(c)) + 0.0722 * linear(blue(c));
    }

    /** WCAG contrast ratio, 1 .. 21. Order of the arguments does not matter. */
    public static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Fills out[] with hue (0..360), saturation (0..1), lightness (0..1). */
    public static void toHsl(int c, float[] out) {
        float r = red(c) / 255f, g = green(c) / 255f, b = blue(c) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2f, d = max - min, h, s;
        if (d <= 0f) {
            h = 0f;
            s = 0f;
        } else {
            s = Math.min(1f, d / (1f - Math.abs(2f * l - 1f)));
            if (max == r) h = ((g - b) / d) % 6f;
            else if (max == g) h = (b - r) / d + 2f;
            else h = (r - g) / d + 4f;
            h *= 60f;
            if (h < 0f) h += 360f;
        }
        out[0] = h;
        out[1] = s;
        out[2] = l;
    }

    /** Opaque colour from hue (degrees), saturation and lightness (0..1). */
    public static int fromHsl(float h, float s, float l) {
        s = clamp01(s);
        l = clamp01(l);
        h = ((h % 360f) + 360f) % 360f;
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float hp = h / 60f;
        float x = c * (1f - Math.abs(hp % 2f - 1f));
        float r, g, b;
        if (hp < 1) { r = c; g = x; b = 0; }
        else if (hp < 2) { r = x; g = c; b = 0; }
        else if (hp < 3) { r = 0; g = c; b = x; }
        else if (hp < 4) { r = 0; g = x; b = c; }
        else if (hp < 5) { r = x; g = 0; b = c; }
        else { r = c; g = 0; b = x; }
        float m = l - c / 2f;
        return argb(255, Math.round((r + m) * 255f), Math.round((g + m) * 255f), Math.round((b + m) * 255f));
    }

    /** max - min of the RGB channels, 0..1. A simple "how colourful" measure that is low for near-black. */
    public static float chroma(int c) {
        int max = Math.max(red(c), Math.max(green(c), blue(c)));
        int min = Math.min(red(c), Math.min(green(c), blue(c)));
        return (max - min) / 255f;
    }

    // ---------------------------------------------------------------- palette

    /**
     * Builds a palette from album art pixels (ARGB, any size; ~64x64 is plenty).
     * Pixels with alpha below 128 are ignored. Returns {@link Colors#FALLBACK} if nothing is usable.
     */
    public static Colors extract(int[] pixels) {
        if (pixels == null || pixels.length == 0) return Colors.FALLBACK;
        int[] count = new int[BUCKETS];
        long[] sumR = new long[BUCKETS], sumG = new long[BUCKETS], sumB = new long[BUCKETS];
        int total = 0;
        for (int c : pixels) {
            if (alpha(c) < 128) continue;
            int r = red(c), g = green(c), b = blue(c);
            int i = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
            count[i]++;
            sumR[i] += r;
            sumG[i] += g;
            sumB[i] += b;
            total++;
        }
        if (total == 0) return Colors.FALLBACK;

        // Average colour and smoothed population of each used bucket.
        int used = 0;
        for (int n : count) if (n > 0) used++;
        int[] colour = new int[used];
        float[] pop = new float[used];
        int k = 0;
        for (int i = 0; i < BUCKETS; i++) {
            int n = count[i];
            if (n == 0) continue;
            colour[k] = argb(255, (int) (sumR[i] / n), (int) (sumG[i] / n), (int) (sumB[i] / n));
            // Similar colours can land in neighbouring buckets; let neighbours add half their weight.
            int r = i >> 8, g = (i >> 4) & 15, b = i & 15;
            float p = n;
            if (r > 0) p += count[i - 256] * 0.5f;
            if (r < 15) p += count[i + 256] * 0.5f;
            if (g > 0) p += count[i - 16] * 0.5f;
            if (g < 15) p += count[i + 16] * 0.5f;
            if (b > 0) p += count[i - 1] * 0.5f;
            if (b < 15) p += count[i + 1] * 0.5f;
            pop[k] = p / total;
            k++;
        }

        // Dominant: mostly population, nudged towards colourful.
        int dom = 0;
        double best = -1;
        for (int i = 0; i < used; i++) {
            double score = pop[i] * (0.35 + 0.65 * Math.min(1f, chroma(colour[i]) * 1.5f));
            if (score > best) { best = score; dom = i; }
        }
        int domColour = colour[dom];
        float[] domHsl = new float[3];
        toHsl(domColour, domHsl);
        boolean domChromatic = chroma(domColour) >= NEUTRAL_CHROMA;

        // Vibrant: colourful and bright, population counts less (sqrt), small bonus for a different hue.
        int vib = -1;
        best = -1;
        float[] hsl = new float[3];
        for (int i = 0; i < used; i++) {
            int c = colour[i];
            float ch = chroma(c);
            float max = Math.max(red(c), Math.max(green(c), blue(c))) / 255f;
            if (ch < 0.25f || max < 0.3f) continue;
            toHsl(c, hsl);
            double hueBonus = 1.0;
            if (domChromatic) {
                float dh = Math.abs(hsl[0] - domHsl[0]);
                if (dh > 180f) dh = 360f - dh;
                hueBonus += 0.25 * dh / 180.0;
            }
            double score = Math.sqrt(pop[i]) * Math.pow(ch, 1.5) * (0.6 + 0.4 * max) * hueBonus;
            if (score > best) { best = score; vib = i; }
        }

        // Background: the dominant hue, rich but dark.
        float bgS = domChromatic ? clamp(domHsl[1], 0.30f, 0.65f) : domHsl[1] * 0.4f;
        float bgL = clamp(domHsl[2] * 0.45f, 0.07f, 0.15f);
        int background = fromHsl(domHsl[0], bgS, bgL);

        int accent;
        if (vib >= 0 || domChromatic) {
            toHsl(vib >= 0 ? colour[vib] : domColour, hsl);
            accent = fromHsl(hsl[0], Math.max(hsl[1], 0.55f), clamp(hsl[2], 0.5f, 0.7f));
        } else {
            accent = FALLBACK_ACCENT; // black/white/grey art
        }
        return finish(background, accent);
    }

    /**
     * Turns a background and accent into a full, readable palette. Guarantees:
     * white-ish primary text >= 7:1, secondary text >= 4.5:1, accent >= 4.5:1 on the background.
     */
    public static Colors finish(int background, int accent) {
        float[] hsl = new float[3];
        int bg = opaque(background);
        toHsl(bg, hsl);
        while (contrast(WHITE, bg) < PRIMARY_CONTRAST && hsl[2] > 0f) {
            hsl[2] = Math.max(0f, hsl[2] - 0.01f);
            bg = fromHsl(hsl[0], hsl[1], hsl[2]);
        }
        int acc = readableOn(opaque(accent), bg, MIN_TEXT_CONTRAST);

        int primary = blend(WHITE, acc, 0.06f);
        if (contrast(primary, bg) < PRIMARY_CONTRAST) primary = WHITE;
        int secondary = mixUntil(bg, primary, 0.6f, MIN_TEXT_CONTRAST);
        int unplayed = mixUntil(bg, primary, 0.22f, UNPLAYED_CONTRAST);
        return new Colors(bg, acc, primary, secondary, acc, unplayed);
    }

    /** Lightens {@code c} (keeping its hue) until it reaches {@code min} contrast on a dark {@code bg}. */
    public static int readableOn(int c, int bg, double min) {
        if (contrast(c, bg) >= min) return c;
        float[] hsl = new float[3];
        toHsl(c, hsl);
        while (hsl[2] < 1f) {
            hsl[2] = Math.min(1f, hsl[2] + 0.02f);
            c = fromHsl(hsl[0], hsl[1], hsl[2]);
            if (contrast(c, bg) >= min) return c;
        }
        return WHITE;
    }

    /** Smallest blend of bg towards fg (starting at t) that reaches the contrast target. */
    private static int mixUntil(int bg, int fg, float t, double min) {
        int c = fg;
        for (; t < 1f; t += 0.02f) {
            c = blend(bg, fg, t);
            if (contrast(c, bg) >= min) return c;
        }
        return fg;
    }

    // ---------------------------------------------------------------- helpers

    private static double linear(int v) {
        double s = v / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static int lerp(int a, int b, float t) { return Math.round(a + (b - a) * t); }

    private static int clamp255(int v) { return v < 0 ? 0 : Math.min(v, 255); }

    private static float clamp01(float v) { return v < 0f ? 0f : Math.min(v, 1f); }

    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : Math.min(v, hi); }
}
