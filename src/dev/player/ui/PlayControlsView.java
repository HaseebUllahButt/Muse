package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AnimationUtils;

/**
 * Play / pause button layered on the wave. One round black button, the same size when paused and when playing;
 * only its icon morphs between play and pause (250 ms) with a slight scale bounce. While the wave is dragged or
 * flung, one small "1:23 / 3:45" label shows the target time above the button; it fades out 600 ms after the
 * release. Touches outside the button are not taken, so they fall through to the wave below.
 */
public class PlayControlsView extends View {

    /** User actions on the controls. */
    public interface Listener {
        /** Tap on play / pause. */
        void onToggle();
        /** Long-press on play / pause. */
        void onStop();
    }

    private static final long MORPH_MS = 250, SEEK_MS = 250, RIPPLE_IN_MS = 300, RIPPLE_OUT_MS = 250;
    private static final long LABEL_IN_MS = 150, LABEL_HOLD_MS = 600, LABEL_OUT_MS = 250;
    private static final int BLACK = 0xFF000000, WHITE = 0xFFFFFFFF, RIPPLE = 0x55999999, LABEL_BG = 0xB3000000;
    /** Start time "on the next drawn frame": a busy main thread right after a tap must not eat into the morph. */
    private static final long PENDING = Long.MIN_VALUE + 1, NEVER = Long.MIN_VALUE;

    private final float maxCircle, minTouch, labelH, labelPad, labelGap;
    private final int touchSlop;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final Path clip = new Path();
    private final float textBaseOffset;

    private Listener listener;

    // icon morph (0 = play triangle .. 1 = pause bars) and the bounce that goes with it
    private float morphFrom, morphTo;
    private long morphStart = NEVER;
    // seeking fade of the button (0 .. 1), 250 ms decelerate(1)
    private float seekFrom, seekTo;
    private long seekStart = NEVER;
    // target-time label: in while seeking, out 600 ms after release
    private boolean seeking;
    private float labelFrom, labelTo;
    private long labelStart = NEVER, labelOutAt = NEVER;

    // "1:23 / 3:45"
    private final char[] label = new char[40];
    private final char[] tmp = new char[16];
    private int labelN;
    private float labelW;
    private long elapsedSec = Long.MIN_VALUE, durSec = Long.MIN_VALUE;

    // shapes for the current frame
    private float cx, cy, radius;

    // touch
    private boolean down, longFired;
    private float downX, downY;
    private float rippleX, rippleY, rippleMax;
    private long rippleStart = NEVER, rippleRelease = NEVER;
    private final Runnable longPress = this::onLongPress;

    /** Creates the view. Call Ui.init() first. */
    public PlayControlsView(Context c) {
        super(c);
        maxCircle = Ui.dp(90);
        minTouch = Ui.dp(48);
        labelH = Ui.dp(24);
        labelPad = Ui.dp(10);
        labelGap = Ui.dp(10);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        fill.setColor(BLACK);
        icon.setColor(WHITE);
        icon.setStyle(Paint.Style.FILL_AND_STROKE);
        icon.setStrokeJoin(Paint.Join.ROUND);
        text.setColor(WHITE);
        text.setTextSize(Ui.dp(13));
        text.setFontFeatureSettings("tnum");
        ripple.setColor(RIPPLE);
        Paint.FontMetrics fm = text.getFontMetrics();
        textBaseOffset = -(fm.ascent + fm.descent) / 2;
        setTimes(0, -1);
    }

    // ------------------------------------------------------------------ public API

    /** Sets who hears taps and long-presses. */
    public void setListener(Listener l) { listener = l; }

    /** Switches the icon between play and pause; animate = 250 ms morph with a small bounce. */
    public void setPlaying(boolean playing, boolean animate) {
        float t = playing ? 1 : 0;
        long now = now();
        if (t == morphTo && (animate || morphValue(now) == t)) return;
        morphFrom = animate ? morphValue(now) : t;
        morphTo = t;
        morphStart = animate && isShown() ? PENDING : NEVER;
        invalidate();
    }

    /** Sets the time shown by the seek label (the target while seeking); a total of 0 or less shows --:--. */
    public void setTimes(long elapsedMs, long durationMs) {
        long es = Math.max(0, elapsedMs) / 1000;
        long ds = durationMs <= 0 ? -1 : durationMs / 1000;
        if (es == elapsedSec && ds == durSec) return;
        elapsedSec = es;
        durSec = ds;
        int n = WaveMath.formatTime(es * 1000, tmp);
        System.arraycopy(tmp, 0, label, 0, n);
        label[n++] = ' ';
        label[n++] = '/';
        label[n++] = ' ';
        int m = WaveMath.formatTime(ds < 0 ? -1 : ds * 1000, tmp);
        System.arraycopy(tmp, 0, label, n, m);
        labelN = n + m;
        labelW = text.measureText(label, 0, labelN);
        if (labelValue(now()) > 0) invalidate(); // hidden label: no redraw for a ticking clock
    }

    /** Fades the button out and shows the target-time label while the wave is dragged or flung. */
    public void setSeeking(boolean s) {
        if (s == seeking) return;
        seeking = s;
        long now = now();
        seekFrom = seekValue(now);
        seekTo = s ? 1 : 0;
        seekStart = now;
        if (s) {
            cancelPress(now);
            labelFrom = labelValue(now);
            labelTo = 1;
            labelStart = now;
            labelOutAt = NEVER;
        } else {
            labelOutAt = now + LABEL_HOLD_MS;
        }
        invalidate();
    }

    // ------------------------------------------------------------------ animation values

    private static long now() { return AnimationUtils.currentAnimationTimeMillis(); }

    private float morphT(long now) {
        if (morphStart == NEVER) return 1;
        if (morphStart == PENDING) return 0;
        return Math.min(1f, Math.max(0f, (now - morphStart) / (float) MORPH_MS));
    }

    private float morphValue(long now) {
        float t = morphT(now);
        return t >= 1 ? morphTo : Ease.lerp(morphFrom, morphTo, Ease.ACCEL_DECEL.getInterpolation(t));
    }

    /** Small dip and settle over the morph: 1 -> about 0.95 -> about 1.01 -> 1. */
    private float bounce(long now) {
        float t = morphT(now);
        if (t >= 1 || morphStart == NEVER) return 1;
        return 1f - 0.1f * (float) (Math.sin(2.5 * Math.PI * t) * Math.exp(-3.0 * t)) * (1f - t);
    }

    private float seekValue(long now) {
        if (seekStart == NEVER) return seekTo;
        float t = (now - seekStart) / (float) SEEK_MS;
        if (t >= 1) return seekTo;
        return Ease.lerp(seekFrom, seekTo, Ease.DECEL1.getInterpolation(Math.max(0, t)));
    }

    private float labelValue(long now) {
        if (labelOutAt != NEVER && now >= labelOutAt) {
            // the hold after the release is over: fade out from wherever the label is
            labelFrom = labelValueRaw(labelOutAt);
            labelTo = 0;
            labelStart = labelOutAt;
            labelOutAt = NEVER;
        }
        return labelValueRaw(now);
    }

    private float labelValueRaw(long now) {
        if (labelStart == NEVER) return labelTo;
        long ms = labelTo > labelFrom ? LABEL_IN_MS : LABEL_OUT_MS;
        float t = (now - labelStart) / (float) ms;
        if (t >= 1) return labelTo;
        return Ease.lerp(labelFrom, labelTo, Ease.DECEL1.getInterpolation(Math.max(0, t)));
    }

    private boolean animating(long now) {
        return morphStart == PENDING || morphStart != NEVER && now - morphStart < MORPH_MS
                || seekStart != NEVER && now - seekStart < SEEK_MS
                || labelOutAt != NEVER
                || labelStart != NEVER && now - labelStart < LABEL_OUT_MS
                || rippleStart != NEVER
                && (rippleRelease == NEVER ? now - rippleStart < RIPPLE_IN_MS : now - rippleRelease < RIPPLE_OUT_MS);
    }

    // ------------------------------------------------------------------ drawing

    private void layoutShapes() {
        cx = getWidth() * 0.5f;
        cy = getHeight() * 0.5f;
        radius = Math.min(getHeight(), maxCircle) / 2;
    }

    @Override protected void onDraw(Canvas c) {
        long now = now();
        if (morphStart == PENDING) morphStart = now;
        layoutShapes();
        float a = 1 - seekValue(now);
        if (a > 0) {
            float s = bounce(now);
            int sc = c.save();
            c.scale(s, s, cx, cy);
            fill.setAlpha(Math.round(255 * a));
            c.drawCircle(cx, cy, radius, fill);
            if (rippleStart != NEVER) drawRipple(c, now, a);
            drawIcon(c, morphValue(now), a);
            c.restoreToCount(sc);
        }
        float la = labelValue(now);
        if (la > 0) drawLabel(c, la);
        if (animating(now)) postInvalidateOnAnimation();
        else if (rippleRelease != NEVER) rippleStart = rippleRelease = NEVER;
    }

    /**
     * The icon as two four-corner shapes. At m = 0 they are the left and right halves of the play triangle; at
     * m = 1 they are the two pause bars. Every corner glides in a straight line, so the shapes morph.
     */
    private void drawIcon(Canvas c, float m, float alpha) {
        float d = radius * 2;
        // play triangle, centroid on the button centre
        float h = d * 0.36f, w = h * 0.866f, xl = cx - w / 3, xm = xl + w / 2, xr = xl + w;
        float top = cy - h / 2, bot = cy + h / 2;
        // pause bars: the 24 dp pause glyph at 1.8x, scaled with the button
        float u = d / Ui.dp(90) * Ui.dp(1.8f), bw = 4 * u, bh = 14 * u;
        float pt = cy - bh / 2, pb = cy + bh / 2;
        float l1 = cx - 6 * u, r1 = l1 + bw, l2 = cx + 2 * u, r2 = l2 + bw;
        icon.setStrokeWidth(Ease.lerp(h * 0.1f, u * 1.2f, m));
        icon.setAlpha(Math.round(255 * alpha));
        shape.reset();
        // left piece: the triangle's left half -> the left bar
        quad(Ease.lerp(xl, l1, m), Ease.lerp(top, pt, m),
                Ease.lerp(xm, r1, m), Ease.lerp(top + h / 4, pt, m),
                Ease.lerp(xm, r1, m), Ease.lerp(bot - h / 4, pb, m),
                Ease.lerp(xl, l1, m), Ease.lerp(bot, pb, m));
        // right piece: the triangle's tip -> the right bar
        quad(Ease.lerp(xm, l2, m), Ease.lerp(top + h / 4, pt, m),
                Ease.lerp(xr, r2, m), Ease.lerp(cy, pt, m),
                Ease.lerp(xr, r2, m), Ease.lerp(cy, pb, m),
                Ease.lerp(xm, l2, m), Ease.lerp(bot - h / 4, pb, m));
        c.drawPath(shape, icon);
    }

    private void quad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3) {
        shape.moveTo(x0, y0);
        shape.lineTo(x1, y1);
        shape.lineTo(x2, y2);
        shape.lineTo(x3, y3);
        shape.close();
    }

    private void drawLabel(Canvas c, float a) {
        float w = labelW + 2 * labelPad;
        float bottom = cy - radius - labelGap, top = bottom - labelH;
        if (top < 0) { top = 0; bottom = labelH; }
        float left = cx - w / 2, r = labelH / 2;
        fill.setAlpha(Math.round((LABEL_BG >>> 24) * a));
        c.drawRoundRect(left, top, left + w, bottom, r, r, fill);
        text.setAlpha(Math.round(255 * a));
        c.drawText(label, 0, labelN, cx - labelW / 2, (top + bottom) / 2 + textBaseOffset, text);
    }

    private void drawRipple(Canvas c, long now, float a) {
        float t = Math.min(1, (now - rippleStart) / (float) RIPPLE_IN_MS);
        float rad = rippleMax * Ease.DECEL1.getInterpolation(t);
        float al = 1;
        if (rippleRelease != NEVER) al = 1 - Math.min(1, (now - rippleRelease) / (float) RIPPLE_OUT_MS);
        if (al <= 0) return;
        clip.reset();
        clip.addCircle(cx, cy, radius, Path.Direction.CW);
        int sc = c.save();
        c.clipPath(clip);
        ripple.setAlpha(Math.round((RIPPLE >>> 24) * al * a));
        c.drawCircle(rippleX, rippleY, rad, ripple);
        c.restoreToCount(sc);
    }

    // ------------------------------------------------------------------ touch

    private boolean hit(float x, float y) {
        if (seekValue(now()) >= 0.5f) return false;
        float r = Math.max(radius, minTouch / 2), dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        long now = now();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                layoutShapes();
                float x = ev.getX(), y = ev.getY();
                if (!hit(x, y)) return false;
                down = true;
                longFired = false;
                downX = x;
                downY = y;
                rippleX = x;
                rippleY = y;
                rippleMax = (float) Math.hypot(Math.abs(x - cx) + radius, Math.abs(y - cy) + radius);
                rippleStart = now;
                rippleRelease = NEVER;
                invalidate();
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (down && Math.hypot(ev.getX() - downX, ev.getY() - downY) > touchSlop) cancelPress(now);
                return true;
            case MotionEvent.ACTION_UP: {
                boolean tap = down && !longFired;
                cancelPress(now);
                if (tap && listener != null) listener.onToggle();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelPress(now);
                return true;
        }
        return true;
    }

    private void onLongPress() {
        if (!down) return;
        longFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener != null) listener.onStop();
    }

    private void cancelPress(long now) {
        removeCallbacks(longPress);
        down = false;
        if (rippleStart != NEVER && rippleRelease == NEVER) {
            rippleRelease = now;
            invalidate();
        }
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(longPress);
        down = false;
        rippleStart = rippleRelease = NEVER;
        super.onDetachedFromWindow();
    }
}
