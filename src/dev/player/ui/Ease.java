package dev.player.ui;

import android.animation.TimeInterpolator;

/** Easing curves used across the UI (see ~/re/poweramp/spec.md "Units"). */
public final class Ease {
    private Ease() {}

    /** 1-(1-t)^3. */
    public static final TimeInterpolator OUT_CUBIC = t -> { float u = 1 - t; return 1 - u * u * u; };
    /** decelerate(1): 1-(1-t)^2. */
    public static final TimeInterpolator DECEL1 = t -> { float u = 1 - t; return 1 - u * u; };
    /** decelerate(2): 1-(1-t)^4. */
    public static final TimeInterpolator DECEL2 = t -> { float u = 1 - t; u *= u; return 1 - u * u; };
    /** Accelerate-decelerate (cosine). */
    public static final TimeInterpolator ACCEL_DECEL = t -> (float) (Math.cos((t + 1) * Math.PI) / 2 + 0.5);
    /** Programmatic track change on the cover pager, 550 ms. */
    public static final TimeInterpolator PAGER_JUMP = bezier(0.5f, 0.1f, 0.15f, 0.99f);
    /** Wave seekbar fling decay and spring-back. */
    public static final TimeInterpolator WAVE = bezier(0.103f, 0.389f, 0.307f, 0.966f);

    /** CSS-style cubic-bezier(x1,y1,x2,y2) easing. */
    public static TimeInterpolator bezier(float x1, float y1, float x2, float y2) {
        return t -> {
            if (t <= 0) return 0;
            if (t >= 1) return 1;
            float s = t; // solve x(s) = t with Newton, fall back to bisection
            for (int i = 0; i < 8; i++) {
                float x = bz(s, x1, x2) - t;
                if (Math.abs(x) < 1e-5f) return bz(s, y1, y2);
                float d = bzd(s, x1, x2);
                if (Math.abs(d) < 1e-6f) break;
                s -= x / d;
            }
            float lo = 0, hi = 1; s = t;
            for (int i = 0; i < 30; i++) {
                float x = bz(s, x1, x2);
                if (Math.abs(x - t) < 1e-5f) break;
                if (x < t) lo = s; else hi = s;
                s = (lo + hi) / 2;
            }
            return bz(s, y1, y2);
        };
    }

    private static float bz(float s, float p1, float p2) {
        float u = 1 - s;
        return 3 * u * u * s * p1 + 3 * u * s * s * p2 + s * s * s;
    }

    private static float bzd(float s, float p1, float p2) {
        float u = 1 - s;
        return 3 * u * u * p1 + 6 * u * s * (p2 - p1) + 3 * s * s * (1 - p2);
    }

    public static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    public static float clamp(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }
}
