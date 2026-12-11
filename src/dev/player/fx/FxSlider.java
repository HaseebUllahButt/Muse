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
 * A horizontal -15..+15 dB slider with 0 in the middle (used for the preamp). Shows its name on the
 * left and the value on the right, above the track. Drag anywhere on it; double-tap for 0.
 */
final class FxSlider extends View {
    interface Listener {
        void onSlider(float db);
        void onSliderReset();
    }

    private static final float MAX = Eq.MAX_DB;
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
        super(c);
        this.name = name;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        trackP.setStrokeWidth(Ui.dp(4));
        trackP.setStrokeCap(Paint.Cap.ROUND);
        trackP.setColor(0xFF2C2C2C);
        fillP.setStrokeWidth(Ui.dp(4));
        fillP.setStrokeCap(Paint.Cap.ROUND);
        tickP.setStrokeWidth(Ui.dp(2));
        tickP.setStrokeCap(Paint.Cap.ROUND);
        tickP.setColor(0xFF4A4A4A);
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
    private float xOf(float v) { return left() + (v + MAX) / (2 * MAX) * (right() - left()); }

    @Override protected void onDraw(Canvas c) {
        int acc = on ? FxStyle.ACCENT : FxStyle.ACCENT_DIM;
        float ty = trackY();
        c.drawText(name, left(), Ui.dp(22), textP);
        valueP.setColor(val == 0 ? Ui.TEXT_SECONDARY : acc);
        c.drawText(FxStyle.db(val) + " dB", right(), Ui.dp(22), valueP);
        c.drawLine(left(), ty, right(), ty, trackP);
        float zx = xOf(0);
        c.drawLine(zx, ty - Ui.dp(7), zx, ty + Ui.dp(7), tickP);
        float vx = xOf(val);
        if (val != 0) {
            fillP.setColor(acc);
            c.drawLine(zx, ty, vx, ty, fillP);
        }
        if (active) {
            thumbP.setColor((acc & 0x00FFFFFF) | 0x40000000);
            c.drawCircle(vx, ty, Ui.dp(18), thumbP);
        }
        thumbP.setColor(acc);
        c.drawCircle(vx, ty, Ui.dp(active ? 10 : 9), thumbP);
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
                float v = downVal + dx / (right() - left()) * 2 * MAX;
                v = Math.max(-MAX, Math.min(MAX, v));
                if (Math.abs(v) < 0.35f) v = 0;
                v = Math.round(v * 10f) / 10f;
                if (v != val) {
                    if ((val != 0 && v == 0) || (val < 0 && v > 0) || (val > 0 && v < 0)) {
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
