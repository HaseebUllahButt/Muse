package dev.player.fx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import dev.player.ui.Ui;

/**
 * A horizontal slider, by default -15..+15 dB with 0 in the middle (used for the preamp). Shows its
 * name on the left and the value on the right, above the track. Drag anywhere on it; double-tap
 * resets. Other ranges (balance, width) pass their own min, max, rest value and label.
 */
final class FxSlider extends View {
    interface Listener {
        void onSlider(float db);
        void onSliderReset();
    }

    private final float min, max, zero, snap, step;
    private final java.util.function.Function<Float, String> label;
    private final String name;
    private float val;
    private boolean on = true, active, dragging;
    private Listener listener;
    private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG), fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbP = new Paint(Paint.ANTI_ALIAS_FLAG), textP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valueP = new Paint(Paint.ANTI_ALIAS_FLAG), tickP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float downX, downVal;
    private long lastTap;
    private final int slop;

    FxSlider(Context c, String name) {
        this(c, name, -Eq.MAX_DB, Eq.MAX_DB, 0, 0.35f, 0.1f, v -> FxStyle.db(v) + " dB");
    }

    /** zero = rest value (the tick, and where double-tap goes); snap = pull to it; step = rounding. */
    FxSlider(Context c, String name, float min, float max, float zero, float snap, float step,
             java.util.function.Function<Float, String> label) {
        super(c);
        this.name = name;
        this.min = min; this.max = max; this.zero = zero; this.snap = snap; this.step = step; this.label = label;
        val = zero;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        trackP.setStrokeWidth(Ui.dp(4));
        trackP.setStrokeCap(Paint.Cap.ROUND);
        trackP.setColor(0xFF393939);
        fillP.setStrokeWidth(Ui.dp(4));
        fillP.setStrokeCap(Paint.Cap.ROUND);
        tickP.setStrokeWidth(Ui.dp(2));
        tickP.setStrokeCap(Paint.Cap.ROUND);
        tickP.setColor(0xFF777777);
        textP.setTextSize(Ui.dp(14));
        textP.setColor(Ui.TEXT_PRIMARY);
        textP.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        valueP.setTextSize(Ui.dp(14));
        valueP.setTextAlign(Paint.Align.RIGHT);
        valueP.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void setListener(Listener l) { listener = l; }
    void setValue(float v) { if (!active && v != val) { val = v; invalidate(); } }
    void setOn(boolean v) { if (on != v) { on = v; invalidate(); } }

    private float left() { return Ui.dp(18); }
    private float right() { return getWidth() - Ui.dp(18); }
    private float trackY() { return getHeight() - Ui.dp(18); }
    private float xOf(float v) { return left() + (v - min) / (max - min) * (right() - left()); }

    @Override protected void onDraw(Canvas c) {
        int acc = on ? FxStyle.ACCENT : FxStyle.ACCENT_DIM;
        float ty = trackY();
        c.drawText(name, left(), Ui.dp(22), textP);
        valueP.setColor(val == zero ? Ui.TEXT_SECONDARY : acc);
        String reading = label.apply(val);
        float available = right() - left() - textP.measureText(name) - Ui.dp(5);
        valueP.setTextSize(Ui.dp(14));
        if (available > 0 && valueP.measureText(reading) > available)
            valueP.setTextSize(valueP.getTextSize() * available / valueP.measureText(reading));
        c.drawText(reading, right(), Ui.dp(22), valueP);
        c.drawLine(left(), ty, right(), ty, trackP);
        float zx = xOf(zero);
        c.drawLine(zx, ty - Ui.dp(7), zx, ty + Ui.dp(7), tickP);
        float vx = xOf(val);
        if (val != zero) {
            fillP.setColor(acc);
            c.drawLine(zx, ty, vx, ty, fillP);
        }
        if (active) {
            thumbP.setColor((acc & 0x00FFFFFF) | 0x40000000);
            c.drawCircle(vx, ty, Ui.dp(18), thumbP);
        }
        thumbP.setColor(acc);
        c.drawCircle(vx, ty, Ui.dp(active ? 9 : 7), thumbP);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                long now = SystemClock.uptimeMillis();
                if (now - lastTap < 280) {
                    lastTap = 0;
                    if (listener != null) listener.onSliderReset();
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    return true;
                }
                lastTap = now;
                downX = e.getX();
                downVal = val;
                active = true;
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!active) return true;
                float dx = e.getX() - downX;
                if (!dragging) {
                    if (Math.abs(dx) < slop) return true;
                    dragging = true;
                    lastTap = 0;
                    downX = e.getX();
                    dx = 0;
                }
                float v = downVal + dx / (right() - left()) * (max - min);
                v = Math.max(min, Math.min(max, v));
                if (Math.abs(v - zero) < snap) v = zero;
                v = Math.round(v / step) * step;
                if (v != val) {
                    if ((val != zero && v == zero) || (val < zero && v > zero) || (val > zero && v < zero)) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    val = v;
                    if (listener != null) listener.onSlider(v);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                active = false;
                dragging = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }
}
