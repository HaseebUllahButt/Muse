package dev.player.fx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import dev.player.ui.Ui;

/**
 * A rotary knob for -15..+15 dB. Turn it by dragging around the centre; double-tap for 0.
 * Draws a 270 degree scale, a glowing arc from 0 to the value, the knob body with a pointer,
 * the value in the middle and the name underneath.
 */
final class KnobView extends View {
    interface Listener {
        void onKnob(KnobView k, float db);
        void onKnobReset(KnobView k);
    }

    private static final float MAX = Eq.MAX_DB, SWEEP = 135f;
    private static final long DOUBLE_TAP_MS = 280;

    private final String name;
    private float val, reported;
    private boolean on = true, active;
    private Listener listener;

    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG), tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private float cx, cy, r;
    private float lastAngle;
    private long lastTap;

    KnobView(Context c, String name) {
        super(c);
        this.name = name;
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        tick.setStrokeCap(Paint.Cap.ROUND);
        tick.setStrokeWidth(Ui.dp(1.5f));
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Ui.dp(1));
        ring.setColor(0xFF3A3A3A);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setTextAlign(Paint.Align.CENTER);
        label.setColor(Ui.TEXT_SECONDARY);
        label.setTextSize(Ui.dp(13));
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void setListener(Listener l) { listener = l; }
    void setValue(float v) {
        if (active) return;                 // the finger owns the value while turning
        if (v != val) { val = v; reported = v; invalidate(); }
    }
    float value() { return val; }
    void setOn(boolean v) { if (on != v) { on = v; invalidate(); } }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float labelH = Ui.dp(24);
        r = Math.min(w, h - labelH) / 2f - Ui.dp(4);
        cx = w / 2f;
        cy = r + Ui.dp(4);
        body.setShader(new RadialGradient(cx, cy - r * 0.35f, r * 1.1f, 0xFF3A3A3A, 0xFF1A1A1A, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas c) {
        if (r <= 0) return;
        int acc = on ? FxStyle.ACCENT : FxStyle.ACCENT_DIM;
        float scaleR = r - Ui.dp(3);
        // ticks around the scale
        for (int i = 0; i <= 30; i++) {
            float a = (float) Math.toRadians(-90 - SWEEP + i * (2 * SWEEP / 30));
            float v = -MAX + i;
            boolean lit = (val > 0 && v > 0 && v <= val) || (val < 0 && v < 0 && v >= val);
            boolean major = i % 5 == 0;
            tick.setColor(lit ? acc : (major ? 0xFF4A4A4A : 0xFF303030));
            float r1 = scaleR - (major ? Ui.dp(7) : Ui.dp(4)), r2 = scaleR;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, tick);
        }
        // value arc
        float ar = scaleR - Ui.dp(12);
        oval.set(cx - ar, cy - ar, cx + ar, cy + ar);
        arc.setStrokeWidth(Ui.dp(3));
        arc.setColor(0xFF2A2A2A);
        c.drawArc(oval, -90 - SWEEP, 2 * SWEEP, false, arc);
        if (val != 0) {
            arc.setColor(acc);
            c.drawArc(oval, -90, val / MAX * SWEEP, false, arc);
        }
        // knob body
        float br = ar - Ui.dp(8);
        c.drawCircle(cx, cy, br, body);
        ring.setColor(active ? (acc & 0x00FFFFFF) | 0x90000000 : 0xFF3A3A3A);
        c.drawCircle(cx, cy, br, ring);
        // pointer: a short line at the rim of the knob
        double a = Math.toRadians(-90 + val / MAX * SWEEP);
        float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
        dot.setColor(acc);
        dot.setStrokeWidth(Ui.dp(3));
        dot.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx + cos * (br - Ui.dp(9)), cy + sin * (br - Ui.dp(9)), cx + cos * (br - Ui.dp(3)),
                cy + sin * (br - Ui.dp(3)), dot);
        // value and name
        text.setColor(val == 0 ? Ui.TEXT_SECONDARY : Ui.TEXT_PRIMARY);
        text.setTextSize(Ui.dp(15));
        c.drawText(FxStyle.db(val), cx, cy + Ui.dp(4), text);
        text.setTextSize(Ui.dp(10));
        text.setColor(Ui.TEXT_META);
        c.drawText("dB", cx, cy + Ui.dp(17), text);
        label.setColor(active ? Ui.TEXT_PRIMARY : Ui.TEXT_SECONDARY);
        c.drawText(name, cx, getHeight() - Ui.dp(6), label);
    }

    private float angle(float x, float y) { return (float) Math.toDegrees(Math.atan2(y - cy, x - cx)); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float dx = e.getX() - cx, dy = e.getY() - cy;
                if (dx * dx + dy * dy > (r + Ui.dp(16)) * (r + Ui.dp(16))) return false;
                long now = SystemClock.uptimeMillis();
                if (now - lastTap < DOUBLE_TAP_MS) {
                    lastTap = 0;
                    if (listener != null) listener.onKnobReset(this);
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    return true;
                }
                lastTap = now;
                lastAngle = angle(e.getX(), e.getY());
                active = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!active) return true;
                float dx = e.getX() - cx, dy = e.getY() - cy;
                if (dx * dx + dy * dy < (r * 0.18f) * (r * 0.18f)) return true;   // too close to the middle to tell
                float a = angle(e.getX(), e.getY());
                float d = a - lastAngle;
                if (d > 180) d -= 360;
                if (d < -180) d += 360;
                lastAngle = a;
                if (Math.abs(d) > 0.01f) lastTap = 0;
                float v = val + d / SWEEP * MAX;
                v = Math.max(-MAX, Math.min(MAX, v));
                float shown = Math.abs(v) < 0.3f ? 0f : Math.round(v * 10f) / 10f;
                if ((reported != 0 && shown == 0) || (reported < 0 && shown > 0) || (reported > 0 && shown < 0)) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                boolean changed = shown != reported;
                reported = shown;
                // keep the raw value while turning so small moves add up; report the rounded one
                val = v;
                if (changed && listener != null) listener.onKnob(this, shown);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (active) {
                    active = false;
                    val = reported;
                    invalidate();
                }
                return true;
            default:
                return true;
        }
    }
}
