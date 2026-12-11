package dev.player.viz;

import android.media.audiofx.Visualizer;
import android.util.Log;

/**
 * Reads the music the player is making and turns it into {@link #BANDS} loudness values (0..1),
 * low notes first, on a log scale, plus an overall level.
 *
 * <p>Uses {@link Visualizer} on the player's own audio session. It only listens: the sound is not
 * changed. The view polls it once per frame (60 Hz, above the 20 Hz the capture listener allows),
 * reading FFT and waveform into fixed buffers, so nothing is allocated per frame.
 *
 * <p>Debug only: {@link #fillSynthetic} makes a music-like test signal for the silent test copy,
 * where the player volume is 0 and the real capture is all zeros.
 */
final class VizEngine {
    static final int BANDS = 32;
    private static final String TAG = "Viz";
    private static final float F_LO = 40f, F_HI = 16000f;

    private Visualizer vis;
    private byte[] fft = new byte[1024], wave = new byte[1024];
    private int n = 1024, rate = 44100;
    private final float[] bandLo = new float[BANDS + 1];
    /** Overall loudness of the last capture, 0..1 (from the waveform). */
    float level;

    VizEngine() { buildBands(); }

    /** Starts listening to the session. False when Android refuses (no permission, busy...). */
    boolean open(int session) {
        close();
        try {
            Visualizer v = new Visualizer(session);
            int[] range = Visualizer.getCaptureSizeRange();
            int size = Math.min(1024, range[1]);
            v.setCaptureSize(size);
            v.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
            if (v.setEnabled(true) != Visualizer.SUCCESS) { v.release(); return false; }
            vis = v;
            n = v.getCaptureSize();
            rate = Math.max(8000, v.getSamplingRate() / 1000);
            if (fft.length != n) { fft = new byte[n]; wave = new byte[n]; }
            buildBands();
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "visualizer open failed: " + e);
            close();
            return false;
        }
    }

    boolean isOpen() { return vis != null; }

    void close() {
        if (vis == null) return;
        try { vis.setEnabled(false); } catch (RuntimeException ignored) { }
        try { vis.release(); } catch (RuntimeException ignored) { }
        vis = null;
    }

    /**
     * Reads the latest sound into out[BANDS] (0..1, before smoothing). Returns false when there is no
     * data or it is pure silence.
     */
    boolean poll(float[] out) {
        if (vis == null) return false;
        try {
            if (vis.getFft(fft) != Visualizer.SUCCESS) return false;
            if (vis.getWaveForm(wave) != Visualizer.SUCCESS) return false;
        } catch (RuntimeException e) {
            return false;
        }
        return analyse(out);
    }

    /** Turns the FFT and waveform buffers into bands and a level. False on silence. */
    private boolean analyse(float[] out) {
        double sum = 0;
        for (int i = 0; i < n; i++) { int s = (wave[i] & 0xFF) - 128; sum += s * s; }
        float rms = (float) Math.sqrt(sum / n) / 128f;
        level = clamp01(rms * 2.4f);
        float bin = rate / (float) n, peak = 0f;
        int half = n / 2;
        for (int b = 0; b < BANDS; b++) {
            float lo = bandLo[b] / bin, hi = bandLo[b + 1] / bin;
            float m;
            if (hi - lo < 1f) {
                // Narrow band (low notes): read between the two nearest bins.
                float c = (lo + hi) * 0.5f;
                int k = (int) c;
                float f = c - k;
                m = mag(k, half) * (1f - f) + mag(k + 1, half) * f;
            } else {
                m = 0f;
                for (int k = (int) Math.ceil(lo), e = Math.min(half, (int) hi); k <= e; k++) m = Math.max(m, mag(k, half));
            }
            float t = b / (float) (BANDS - 1);
            // dB with a gentle tilt so high notes (which carry less energy) still show.
            float db = 20f * (float) Math.log10(m + 0.5f) + 12f * t;
            float v = clamp01((db - 2f) / 38f);
            out[b] = v;
            if (v > peak) peak = v;
        }
        return rms > 0.002f || peak > 0.05f;
    }

    private float mag(int k, int half) {
        if (k <= 0) return 0f;
        if (k >= half) return Math.abs((float) fft[1]);
        float re = fft[2 * k], im = fft[2 * k + 1];
        return (float) Math.sqrt(re * re + im * im);
    }

    private void buildBands() {
        double ratio = Math.pow(F_HI / F_LO, 1.0 / BANDS);
        double f = F_LO;
        for (int b = 0; b <= BANDS; b++) { bandLo[b] = (float) f; f *= ratio; }
    }

    // ---- Debug only: a music-like test signal ----

    private int seed = 0x2545F491;

    /** Debug only. Fills out[] from a made-up song (kick, snare, hats, a moving melody). */
    boolean fillSynthetic(float[] out, long nanos) {
        double t = nanos / 1e9;
        double beat = 60.0 / 118.0;
        double pb = t % beat, p2 = t % (2 * beat), p8 = t % (beat / 2);
        float kick = (float) Math.exp(-pb / 0.11);
        float snare = p2 > beat ? (float) Math.exp(-(p2 - beat) / 0.16) : 0f;
        float hat = (float) Math.exp(-p8 / 0.045);
        float bar = (float) (0.75 + 0.25 * Math.sin(t * 0.7)); // slow swell
        float mel1 = (float) (500 + 350 * Math.sin(t * 0.9) + 120 * Math.sin(t * 2.3));
        float mel2 = (float) (2400 + 900 * Math.sin(t * 0.55 + 1.0));
        float bin = rate / (float) n;
        int half = n / 2;
        fft[0] = 0;
        fft[1] = 0;
        for (int k = 1; k < half; k++) {
            float f = k * bin;
            float base = 34f / (float) Math.pow(1 + f / 250f, 0.9);
            float m = base * (0.6f + 0.4f * rnd()) * bar;
            m += kick * 90f * gauss(f, 60f, 45f);
            m += snare * 26f * gauss(f, 1800f, 1600f) * (0.6f + 0.4f * rnd());
            m += hat * 9f * gauss(f, 9000f, 4000f) * (0.5f + 0.5f * rnd());
            m += 30f * gauss(f, mel1, 60f) * bar + 12f * gauss(f, mel2, 180f);
            fft[2 * k] = (byte) Math.min(127, (int) m);
            fft[2 * k + 1] = 0;
        }
        float amp = 30f + 60f * kick * bar + 15f * snare;
        for (int i = 0; i < n; i++) {
            double x = i / (double) n;
            double s = Math.sin(2 * Math.PI * (3 * x + t * 2)) * 0.6 + Math.sin(2 * Math.PI * 11 * x) * 0.3 * snare;
            wave[i] = (byte) (128 + (int) (amp * s));
        }
        return analyse(out);
    }

    private static float gauss(float x, float mu, float sigma) {
        float d = (x - mu) / sigma;
        return (float) Math.exp(-0.5f * d * d);
    }

    /** 0..1 pseudo random, no allocation. */
    private float rnd() {
        seed ^= seed << 13;
        seed ^= seed >>> 17;
        seed ^= seed << 5;
        return (seed & 0xFFFF) / 65535f;
    }

    static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }
}
