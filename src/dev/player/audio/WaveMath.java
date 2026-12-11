package dev.player.audio;

import java.util.Arrays;

/** Pure waveform maths used by {@link WaveformExtractor}. No Android classes, so it can be tested on a JVM. */
public final class WaveMath {
    private WaveMath() {}

    /** Smallest bar height, so silence still shows a thin line. */
    public static final float FLOOR = 0.04f;
    /** Below 1 lifts quiet parts gently. */
    private static final double CURVE = 0.75;

    /**
     * Turns raw loudness values (RMS, any scale) into bar heights in [FLOOR, 1].
     * Scale-free: a quiet song and the same song made louder give the same shape.
     * Light 3-tap smoothing, then scaled by the 97th percentile so one spike does not flatten the rest.
     */
    public static float[] normalise(float[] raw) {
        int n = raw == null ? 0 : raw.length;
        float[] out = new float[n];
        if (n == 0) return out;
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            float x = raw[i];
            v[i] = (x > 0f && !Float.isInfinite(x)) ? x : 0f; // NaN, negative, infinity -> 0
        }
        float[] s = new float[n];
        for (int i = 0; i < n; i++) {
            s[i] = 0.2f * v[Math.max(0, i - 1)] + 0.6f * v[i] + 0.2f * v[Math.min(n - 1, i + 1)];
        }
        // Reference levels come from the unsmoothed values, so smoothing cannot widen a lone spike.
        float[] sorted = v.clone();
        Arrays.sort(sorted);
        float max = sorted[n - 1];
        if (max <= 1e-9f) {
            Arrays.fill(out, FLOOR);
            return out;
        }
        float top = sorted[(int) ((n - 1) * 0.97f)];
        float smoothMax = 0f;
        for (float x : s) smoothMax = Math.max(smoothMax, x);
        top = Math.min(top, smoothMax); // the tallest bar always reaches 1
        if (top <= 0f) top = smoothMax;
        float lo = 0.6f * sorted[(int) ((n - 1) * 0.05f)];
        if (lo >= top) lo = 0f;
        float range = top - lo;
        for (int i = 0; i < n; i++) {
            float t = (s[i] - lo) / range;
            if (t < 0f) t = 0f;
            else if (t > 1f) t = 1f;
            out[i] = FLOOR + (1f - FLOOR) * (float) Math.pow(t, CURVE);
        }
        return out;
    }

    /** Averages (shrinking) or repeats (growing) {@code src} into exactly {@code bars} values. */
    public static float[] resample(float[] src, int bars) {
        float[] out = new float[Math.max(0, bars)];
        int n = src == null ? 0 : src.length;
        if (n == 0 || bars <= 0) return out;
        for (int i = 0; i < bars; i++) {
            int a = (int) ((long) i * n / bars);
            int b = (int) ((long) (i + 1) * n / bars);
            if (b <= a) {
                out[i] = src[Math.min(n - 1, (int) ((i + 0.5) * n / bars))];
            } else {
                double sum = 0;
                for (int j = a; j < b; j++) sum += src[j];
                out[i] = (float) (sum / (b - a));
            }
        }
        return out;
    }

    /**
     * A believable, stable fake waveform for when decoding fails. Same key always gives the
     * same bars (String.hashCode is fixed by the Java spec). Values are in [FLOOR, 1].
     */
    public static float[] fake(String key, int bars) {
        float[] out = new float[Math.max(0, bars)];
        if (bars <= 0) return out;
        long[] state = {(key == null ? 0 : key.hashCode()) * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L};
        if (state[0] == 0) state[0] = 1; // xorshift must not start at zero
        double f1 = 1.5 + 3 * rnd(state), p1 = rnd(state);
        double f2 = 7 + 9 * rnd(state), p2 = rnd(state);
        for (int i = 0; i < bars; i++) {
            double x = bars == 1 ? 0.5 : (double) i / (bars - 1);
            double v = 0.55 + 0.22 * Math.sin(2 * Math.PI * (f1 * x + p1))
                    + 0.12 * Math.sin(2 * Math.PI * (f2 * x + p2)) + 0.22 * (rnd(state) - 0.5);
            double env = Math.min(1, (x + 0.02) / 0.06) * Math.min(1, (1 - x + 0.02) / 0.08);
            v = Math.max(0.05, Math.min(1, v)) * env;
            out[i] = (float) Math.max(FLOOR, Math.min(1, v));
        }
        return out;
    }

    /** Packs heights 0..1 into one byte each (for the disk cache). */
    public static byte[] pack(float[] v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) {
            float x = v[i];
            if (!(x > 0f)) x = 0f;
            if (x > 1f) x = 1f;
            b[i] = (byte) Math.round(x * 255f);
        }
        return b;
    }

    public static float[] unpack(byte[] b) {
        float[] v = new float[b.length];
        for (int i = 0; i < b.length; i++) v[i] = (b[i] & 0xFF) / 255f;
        return v;
    }

    /** xorshift64* in [0, 1). */
    private static double rnd(long[] s) {
        long x = s[0];
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        s[0] = x;
        return ((x * 0x2545F4914F6CDD1DL) >>> 11) * 0x1.0p-53;
    }
}
