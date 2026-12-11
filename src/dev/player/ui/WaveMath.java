package dev.player.ui;

/** Pure maths for the wave seekbar block (spec 4.3, 4.4). No Android calls, so it can be unit tested. */
public final class WaveMath {
    private WaveMath() {}

    /** Number of bars in the wave. */
    public static final int BARS = 100;

    // ---------------------------------------------------------------- wave data

    /** Resamples src into dst: bucket peak when shrinking, linear interpolation when growing; values clamped to [0,1]. */
    public static void resample(float[] src, float[] dst) {
        int n = src.length, m = dst.length;
        if (n == 0) { for (int i = 0; i < m; i++) dst[i] = 0; return; }
        if (n == m) { for (int i = 0; i < m; i++) dst[i] = clamp01(src[i]); return; }
        if (n > m) {
            for (int i = 0; i < m; i++) {
                int a = (int) ((long) i * n / m);
                int b = (int) ((long) (i + 1) * n / m);
                if (b <= a) b = a + 1;
                float peak = 0;
                for (int j = a; j < b; j++) { float v = src[j]; if (v > peak) peak = v; }
                dst[i] = clamp01(peak);
            }
        } else {
            for (int i = 0; i < m; i++) {
                float pos = n == 1 ? 0 : (i + 0.5f) * n / m - 0.5f;
                if (pos < 0) pos = 0;
                if (pos > n - 1) pos = n - 1;
                int a = (int) pos;
                int b = Math.min(a + 1, n - 1);
                float f = pos - a;
                dst[i] = clamp01(src[a] + (src[b] - src[a]) * f);
            }
        }
    }

    /** Fills dst with the three-hump placeholder: |sin(2pi*(i+0.5)*3/100)|*0.33 clamped to [0.01,1]. */
    public static void placeholder(float[] dst) {
        int m = dst.length;
        for (int i = 0; i < m; i++) {
            float v = (float) Math.abs(Math.sin(2 * Math.PI * ((i + 0.5) * 3 / m))) * 0.33f;
            dst[i] = v < 0.01f ? 0.01f : v > 1 ? 1 : v;
        }
    }

    static float clamp01(float v) { return v != v ? 0 : v < 0 ? 0 : v > 1 ? 1 : v; }

    // ---------------------------------------------------------------- fling

    private static final int TABLE = 256;
    private static float[] integral;

    /** Integral from 0 to u of (1 - WAVE(s)) ds: the share of v0*T covered after fraction u of the glide. */
    public static float flingIntegral(float u) {
        float[] t = integral;
        if (t == null) t = integral = buildIntegral();
        if (u <= 0) return 0;
        if (u >= 1) return t[TABLE];
        float p = u * TABLE;
        int i = (int) p;
        return t[i] + (t[i + 1] - t[i]) * (p - i);
    }

    private static float[] buildIntegral() {
        float[] t = new float[TABLE + 1];
        int sub = 16;
        double acc = 0;
        double h = 1.0 / (TABLE * sub);
        float prev = 1 - Ease.WAVE.getInterpolation(0);
        for (int i = 0; i < TABLE; i++) {
            for (int k = 1; k <= sub; k++) {
                float s = (float) ((i * sub + k) * h);
                float cur = 1 - Ease.WAVE.getInterpolation(s);
                acc += (prev + cur) * 0.5 * h;
                prev = cur;
            }
            t[i + 1] = (float) acc;
        }
        return t;
    }

    /** Glide duration in ms for a fling at v0 px/s: |v0| / 30000 s. */
    public static float flingDurationMs(float v0) { return Math.abs(v0) / 30000f * 1000f; }

    /** Distance in px covered after elapsedMs of a fling that started at v0 px/s. */
    public static float flingDistance(float v0, float elapsedMs) {
        float T = flingDurationMs(v0);
        if (T <= 0) return 0;
        return v0 * (T / 1000f) * flingIntegral(elapsedMs / T);
    }

    // ---------------------------------------------------------------- overscroll

    /** Shown overscroll for a raw overscroll (both >= 0): k * ln(1 + raw / k), k = 5 dp. */
    public static float rubber(float raw, float k) { return raw <= 0 ? 0 : (float) (k * Math.log1p(raw / k)); }

    /** Inverse of rubber(): the raw overscroll that shows as the given amount. */
    public static float unrubber(float shown, float k) { return shown <= 0 ? 0 : (float) (k * Math.expm1(shown / k)); }

    /** Maps a raw scroll (px, 0..len inside the track) to the shown scroll with log rubber-banding at both ends. */
    public static float mapRaw(float raw, float len, float k) {
        if (raw < 0) return -rubber(-raw, k);
        if (raw > len) return len + rubber(raw - len, k);
        return raw;
    }

    /** Inverse of mapRaw(). */
    public static float unmapShown(float shown, float len, float k) {
        if (shown < 0) return -unrubber(-shown, k);
        if (shown > len) return len + unrubber(shown - len, k);
        return shown;
    }

    /** Gap multiplier while over-scrolled: 1 + over / 20 dp. */
    public static float gapFactor(float over, float twentyDp) { return 1 + Math.max(0, over) / twentyDp; }

    /** Spring-back time in ms: max(500 ms, distance / 1500 px/s). */
    public static long springMs(float distPx) { return Math.max(500L, (long) (Math.abs(distPx) / 1.5f)); }

    // ---------------------------------------------------------------- time text

    /** Writes ms as m:ss (or h:mm:ss from one hour) into out and returns the length; negative shows as --:--. */
    public static int formatTime(long ms, char[] out) {
        if (ms < 0) { out[0] = '-'; out[1] = '-'; out[2] = ':'; out[3] = '-'; out[4] = '-'; return 5; }
        long s = ms / 1000;
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        int n = 0;
        if (h > 0) {
            n = writeNum(h, out, 0);
            out[n++] = ':';
            out[n++] = (char) ('0' + m / 10);
            out[n++] = (char) ('0' + m % 10);
        } else {
            n = writeNum(m, out, 0);
        }
        out[n++] = ':';
        out[n++] = (char) ('0' + sec / 10);
        out[n++] = (char) ('0' + sec % 10);
        return n;
    }

    private static int writeNum(long v, char[] out, int at) {
        if (v >= 10) at = writeNum(v / 10, out, at);
        out[at] = (char) ('0' + v % 10);
        return at + 1;
    }
}
