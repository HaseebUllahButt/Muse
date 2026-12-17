package dev.player.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.view.View;
import android.view.ViewGroup;

/**
 * "Pivot zoom" page swaps for list pages (spec 3.5). Forward: the old page grows to 1.5x and fades out while the new
 * one grows from 0.5x to 1x and fades in, accelerate-decelerate, 250 ms. Back is the reverse. At the end the old page
 * is removed from the container and its scale and alpha are reset, so it can be reused.
 */
public final class PageTransitions {
    private PageTransitions() {}

    /** Timed transition length (ms). */
    public static final long DURATION = 250;
    /** Finish times after a back drag: commit and cancel (ms), spec 2.3. */
    public static final long COMMIT_MS = 250, CANCEL_MS = 500;
    /** Scale the leaving page reaches going forward (and the returning page starts from going back). */
    public static final float BIG = 1.5f;
    /** Scale the entering page starts from going forward (and the leaving page reaches going back). */
    public static final float SMALL = 0.5f;

    /** Sets both pages to forward progress t (0 = only from visible, 1 = only to visible). */
    public static void poseForward(View from, View to, float t) {
        pose(from, Ease.lerp(1f, BIG, t), 1f - t);
        pose(to, Ease.lerp(SMALL, 1f, t), t);
    }

    /** Sets both pages to back progress t (0 = only from visible, 1 = only to visible). */
    public static void poseBack(View from, View to, float t) {
        pose(from, Ease.lerp(1f, SMALL, t), 1f - t);
        pose(to, Ease.lerp(BIG, 1f, t), t);
    }

    /** Clears scale and alpha left by a transition. */
    public static void reset(View v) {
        if (v == null) return;
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.setAlpha(1f);
    }

    /** Swaps to a deeper page: adds to on top if needed, animates, removes from; onEnd may be null. */
    public static ValueAnimator forward(ViewGroup container, View from, View to, Runnable onEnd) {
        attach(container, from, to, true);
        return run(container, from, to, true, 0f, 1f, DURATION, Ease.ACCEL_DECEL, true, onEnd,
                from.getLayerType(), to.getLayerType());
    }

    /** Swaps back to a shallower page: adds to below from if needed, animates, removes from; onEnd may be null. */
    public static ValueAnimator back(ViewGroup container, View from, View to, Runnable onEnd) {
        attach(container, from, to, false);
        return run(container, from, to, false, 0f, 1f, DURATION, Ease.ACCEL_DECEL, true, onEnd,
                from.getLayerType(), to.getLayerType());
    }

    /** Starts a finger-driven back transition; feed it progress and then release it. */
    public static BackDrag beginBack(ViewGroup container, View from, View to) {
        attach(container, from, to, false);
        return new BackDrag(container, from, to);
    }

    /** Commit rule for a back drag: |v| >= 500 dp/s decides by direction (positive = back), else progress > 0.3. */
    public static boolean shouldCommit(float progress, float velocityPxPerSec) {
        return NavMath.commit(progress, velocityPxPerSec / Ui.density);
    }

    /** A back transition driven by a progress float (e.g. from a sideways edge drag). */
    public static final class BackDrag {
        private final ViewGroup container;
        private final View from, to;
        private final int fromLayer, toLayer;
        private float progress;
        private boolean done;
        private ValueAnimator anim;

        BackDrag(ViewGroup c, View from, View to) {
            container = c;
            this.from = from;
            this.to = to;
            // Both pages fade and scale under the finger: draw them through hardware layers for the whole drag.
            fromLayer = from.getLayerType();
            toLayer = to.getLayerType();
            from.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            to.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            setProgress(0);
        }

        /** Sets progress 0..1 and poses both pages. */
        public void setProgress(float p) {
            if (done) return;
            progress = Ease.clamp(p, 0, 1);
            poseBack(from, to, progress);
        }

        /** Current progress. */
        public float getProgress() { return progress; }

        /** Finishes by the commit rule (velocity in px/s, positive = towards back); onEnd(committed) may be null. Returns the decision. */
        public boolean release(float velocityPxPerSec, java.util.function.Consumer<Boolean> onEnd) {
            if (done) return false;
            done = true;
            boolean commit = shouldCommit(progress, velocityPxPerSec);
            anim = run(container, from, to, false, progress, commit ? 1f : 0f, commit ? COMMIT_MS : CANCEL_MS,
                    Ease.ACCEL_DECEL, commit, onEnd == null ? null : () -> onEnd.accept(commit), fromLayer, toLayer);
            return commit;
        }

        /** Stops at once and puts the pages back as they were (to removed, from untouched). */
        public void cancel() {
            if (anim != null) anim.cancel();
            if (done) return;
            done = true;
            from.setLayerType(fromLayer, null);
            to.setLayerType(toLayer, null);
            finish(container, from, to, false);
        }
    }

    // ---------------- internals ----------------

    private static void pose(View v, float scale, float alpha) {
        v.setScaleX(scale);
        v.setScaleY(scale);
        v.setAlpha(Ease.clamp(alpha, 0, 1));
    }

    private static void attach(ViewGroup c, View from, View to, boolean onTop) {
        for (View v : new View[]{from, to}) {
            if (android.os.Build.VERSION.SDK_INT >= 28) v.resetPivot();
            else { v.setPivotX(v.getWidth() / 2f); v.setPivotY(v.getHeight() / 2f); }
        }
        if (to.getParent() == null) {
            int i = c.indexOfChild(from);
            if (onTop || i < 0) c.addView(to);
            else c.addView(to, i);
        }
        to.setVisibility(View.VISIBLE);
        if (onTop) poseForward(from, to, 0);
        else poseBack(from, to, 0);
    }

    private static ValueAnimator run(ViewGroup c, View from, View to, boolean fwd, float t0, float t1, long ms,
                                     TimeInterpolator ip, boolean commit, Runnable onEnd, int fromLayer, int toLayer) {
        from.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        to.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        ValueAnimator a = ValueAnimator.ofFloat(t0, t1);
        a.setDuration(ms);
        a.setInterpolator(ip);
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            if (fwd) poseForward(from, to, t);
            else poseBack(from, to, t);
        });
        a.addListener(new AnimatorListenerAdapter() {
            private boolean ended;

            @Override public void onAnimationEnd(Animator an) {
                if (ended) return;
                ended = true;
                from.setLayerType(fromLayer, null);
                to.setLayerType(toLayer, null);
                finish(c, from, to, commit);
                if (onEnd != null) onEnd.run();
            }
        });
        a.start();
        return a;
    }

    /** Leaves only the winning page in the container, with clean transforms. */
    private static void finish(ViewGroup c, View from, View to, boolean commit) {
        View loser = commit ? from : to;
        reset(from);
        reset(to);
        if (loser.getParent() == c) c.removeView(loser);
    }
}
