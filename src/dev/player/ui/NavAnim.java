package dev.player.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;

/** One reusable float animation: no allocation per run, a frame callback, and an end action that only runs on a natural finish. */
final class NavAnim extends AnimatorListenerAdapter implements ValueAnimator.AnimatorUpdateListener {
    /** Current value. */
    float value;
    private float from, to;
    private boolean canceled;
    private final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
    private final long defaultMs;
    private final TimeInterpolator defaultIp;
    private final Runnable onFrame;
    private Runnable onEnd;

    NavAnim(float initial, long ms, TimeInterpolator ip, Runnable onFrame) {
        value = from = to = initial;
        defaultMs = ms;
        defaultIp = ip;
        this.onFrame = onFrame;
        va.addUpdateListener(this);
        va.addListener(this);
    }

    /** Animates from the current value to target with the default time and curve. */
    void to(float target) {
        if (target == to && (va.isRunning() || value == target)) return;
        start(value, target, defaultMs, defaultIp, null);
    }

    /** Animates from a given start to target; end runs only if the run is not cancelled. */
    void start(float start, float target, long ms, TimeInterpolator ip, Runnable end) {
        cancel();
        value = from = start;
        to = target;
        onEnd = end;
        if (ms <= 0 || start == target) {
            value = target;
            if (onFrame != null) onFrame.run();
            onEnd = null;
            if (end != null) end.run();
            return;
        }
        va.setDuration(ms);
        va.setInterpolator(ip);
        va.start();
    }

    /** Jumps to a value with no animation. */
    void snap(float v) {
        cancel();
        value = from = to = v;
        if (onFrame != null) onFrame.run();
    }

    /** Stops the run where it is; the end action does not run. */
    void cancel() {
        if (va.isStarted()) {
            canceled = true;
            onEnd = null;
            va.cancel();
        }
    }

    boolean running() { return va.isStarted(); }

    float target() { return to; }

    @Override public void onAnimationUpdate(ValueAnimator a) {
        value = from + (to - from) * a.getAnimatedFraction();
        if (onFrame != null) onFrame.run();
    }

    @Override public void onAnimationStart(Animator a) { canceled = false; }

    @Override public void onAnimationCancel(Animator a) { canceled = true; }

    @Override public void onAnimationEnd(Animator a) {
        if (canceled) return;
        value = to;
        if (onFrame != null) onFrame.run();
        Runnable r = onEnd;
        onEnd = null;
        if (r != null) r.run();
    }
}
