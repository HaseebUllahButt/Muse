package dev.player.huddle.opus;

/**
 * Changes the sample rate (for example 44100 to 48000 Hz, which Opus needs) with a
 * windowed-sinc filter. Good quality: the filter removes sound above the new limit cleanly.
 * Feed interleaved 16-bit samples in any amounts; take out floats in -1..1.
 */
public final class Resampler {
    private static final int HALF = 24;               // taps on each side
    private final int channels, up, down;            // out/in = up/down
    private final float[][] phases;                  // [phase][tap]
    private float[] hist;                             // input history, interleaved
    private int histLen;                              // frames in hist
    private long inPos;                               // frames consumed before hist[0]
    private long outFrame;                            // next output frame number

    public Resampler(int inRate, int outRate, int channels) {
        this.channels = channels;
        int g = gcd(inRate, outRate);
        up = outRate / g;
        down = inRate / g;
        double cutoff = Math.min(1.0, (double) outRate / inRate) * 0.94;
        phases = new float[up][2 * HALF];
        for (int p = 0; p < up; p++) {
            double frac = (double) p / up;
            double sum = 0;
            for (int k = 0; k < 2 * HALF; k++) {
                double x = (k - HALF + 1) - frac;        // distance from the wanted point
                double v = cutoff * sinc(cutoff * x) * kaiser(x / HALF, 8.0);
                phases[p][k] = (float) v;
                sum += v;
            }
            for (int k = 0; k < 2 * HALF; k++) phases[p][k] /= sum;   // no level change
        }
        hist = new float[4096 * channels];
        histLen = HALF - 1;                 // silence before the start, so the filter never runs off the edge
        inPos = -(HALF - 1);
    }

    public boolean passthrough() { return up == down; }

    /** Adds frames and returns the new output frames (interleaved floats). */
    public float[] process(short[] in, int frames) {
        ensure(histLen + frames);
        for (int i = 0; i < frames * channels; i++) hist[histLen * channels + i] = in[i] / 32768f;
        histLen += frames;
        return drain(false);
    }

    /** Pushes out the last frames (fills the end with silence). */
    public float[] finish() {
        short[] zeros = new short[HALF * channels];
        ensure(histLen + HALF);
        for (int i = 0; i < zeros.length; i++) hist[histLen * channels + i] = 0;
        histLen += HALF;
        return drain(true);
    }

    private float[] drain(boolean end) {
        // Output frame n sits at input position n*down/up.
        int cap = (int) ((long) histLen * up / down) + 2;
        float[] out = new float[cap * channels];
        int made = 0;
        while (true) {
            long num = outFrame * down;
            long ip = num / up;                    // input frame left of the point
            int phase = (int) (num % up);
            long first = ip - HALF + 1, last = ip + HALF;
            if (last - inPos >= histLen) break;    // need more input
            float[] taps = phases[phase];
            int idx = (int) (first - inPos) * channels;
            if (channels == 2) {
                float l = 0, r = 0;
                for (int k = 0; k < 2 * HALF; k++, idx += 2) { float t = taps[k]; l += t * hist[idx]; r += t * hist[idx + 1]; }
                out[made * 2] = l;
                out[made * 2 + 1] = r;
            } else {
                for (int c = 0; c < channels; c++) {
                    float acc = 0;
                    for (int k = 0, j = idx + c; k < 2 * HALF; k++, j += channels) acc += taps[k] * hist[j];
                    out[made * channels + c] = acc;
                }
            }
            made++;
            outFrame++;
            if (made >= cap) break;
        }
        // Drop history that no future output needs.
        long need = outFrame * down / up - HALF + 1;
        int drop = (int) Math.max(0, Math.min(histLen, need - inPos));
        if (drop > 0) {
            System.arraycopy(hist, drop * channels, hist, 0, (histLen - drop) * channels);
            histLen -= drop;
            inPos += drop;
        }
        if (made * channels == out.length) return out;
        float[] r = new float[made * channels];
        System.arraycopy(out, 0, r, 0, r.length);
        return r;
    }

    private void ensure(int frames) {
        if (frames * channels <= hist.length) return;
        float[] n = new float[Math.max(frames, histLen * 2) * channels];
        System.arraycopy(hist, 0, n, 0, histLen * channels);
        hist = n;
    }

    private static double sinc(double x) { return x == 0 ? 1 : Math.sin(Math.PI * x) / (Math.PI * x); }

    private static double kaiser(double x, double beta) {
        if (Math.abs(x) > 1) return 0;
        return bessel0(beta * Math.sqrt(1 - x * x)) / bessel0(beta);
    }

    private static double bessel0(double x) {
        double sum = 1, term = 1;
        for (int k = 1; k < 30; k++) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; }
        return sum;
    }

    private static int gcd(int a, int b) { return b == 0 ? a : gcd(b, a % b); }
}
