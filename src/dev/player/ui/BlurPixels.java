package dev.player.ui;

/** Pixel maths for the blurred background (spec 5.2). Plain Java on int[] ARGB, so it can be tested off-device. */
final class BlurPixels {
    private BlurPixels() {}

    /** Longest side of the tiny image. */
    static final int SIZE = 32;
    static final int PASSES = 5;
    static final float SATURATION = 1.5f;
    static final float INTENSITY = 1.0f;
    static final float LUMA_R = 0.2125f, LUMA_G = 0.7154f, LUMA_B = 0.0721f;

    /** Size {w, h} with the longest side equal to {@code longest}, keeping the aspect. */
    static int[] targetSize(int w, int h, int longest) {
        if (w >= h) return new int[] {longest, Math.max(1, Math.round(h * (float) longest / w))};
        return new int[] {Math.max(1, Math.round(w * (float) longest / h)), longest};
    }

    /** Runs blur passes and colour step in place; output pixels are opaque. */
    static void process(int[] px, int w, int h) {
        int n = w * h;
        float[] r = new float[n], g = new float[n], b = new float[n];
        for (int i = 0; i < n; i++) {
            int c = px[i];
            float a = (c >>> 24) / 255f; // composite over black
            r[i] = ((c >> 16) & 255) / 255f * a;
            g[i] = ((c >> 8) & 255) / 255f * a;
            b[i] = (c & 255) / 255f * a;
        }

        float[] t = new float[n];
        for (int p = 0; p < PASSES; p++) {
            kawasePass(r, t, w, h); System.arraycopy(t, 0, r, 0, n);
            kawasePass(g, t, w, h); System.arraycopy(t, 0, g, 0, n);
            kawasePass(b, t, w, h); System.arraycopy(t, 0, b, 0, n);
        }

        for (int i = 0; i < n; i++) {
            float l = LUMA_R * r[i] + LUMA_G * g[i] + LUMA_B * b[i];
            int rr = to255((l + (r[i] - l) * SATURATION) * INTENSITY);
            int gg = to255((l + (g[i] - l) * SATURATION) * INTENSITY);
            int bb = to255((l + (b[i] - l) * SATURATION) * INTENSITY);
            px[i] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
        }
    }

    /**
     * One 4-tap diagonal pass. Each tap is a bilinear sample at a diagonal texel corner
     * (x +/- 0.5, y +/- 0.5), so the pass reaches +/-1 texel; edges are clamped.
     * Sampling at corners (not at whole texels) keeps the two checkerboard halves mixing.
     */
    static void kawasePass(float[] s, float[] d, int w, int h) {
        for (int y = 0; y < h; y++) {
            int ym = Math.max(y - 1, 0) * w, yc = y * w, yp = Math.min(y + 1, h - 1) * w;
            for (int x = 0; x < w; x++) {
                int xm = Math.max(x - 1, 0), xp = Math.min(x + 1, w - 1);
                float c = s[yc + x];
                float tl = s[ym + xm] + s[ym + x] + s[yc + xm] + c;
                float tr = s[ym + x] + s[ym + xp] + c + s[yc + xp];
                float bl = s[yc + xm] + c + s[yp + xm] + s[yp + x];
                float br = c + s[yc + xp] + s[yp + x] + s[yp + xp];
                d[yc + x] = (tl + tr + bl + br) * (1f / 16f);
            }
        }
    }

    private static int to255(float v) {
        if (v <= 0f) return 0;
        if (v >= 1f) return 255;
        return (int) (v * 255f + 0.5f);
    }
}
