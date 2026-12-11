package dev.player.fx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import dev.player.ui.Ease;
import dev.player.ui.Ui;

/**
 * The 10 band sliders of the equalizer, drawn as one card: a grid, a smooth curve through the band
 * points (and, when bass or treble is used, a dashed line for the full response), a thumb per band,
 * the dB value on top and the frequency below. Drag a column up or down to change that band;
 * double-tap a band to put it back to 0.
 */
final class EqGraphView extends View {
    interface Listener {
        void onBand(int band, float db);
        /** Double-tap: put the band back to 0 (the owner animates it). */
        void onBandReset(int band);
        void onDragState(boolean dragging);
    }

    private static final float MAX = Eq.MAX_DB;
    private static final long DOUBLE_TAP_MS = 280;

    private final float[] vals = new float[Eq.BANDS];
    private float bass, treble;
    private boolean on = true;
    private Listener listener;

    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG), zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curve = new Paint(Paint.ANTI_ALIAS_FLAG), total = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG), value = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scale = new Paint(Paint.ANTI_ALIAS_FLAG), hole = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path(), fillPath = new Path(), totalPath = new Path();
    private final RectF plot = new RectF();
    private float colW;
    private int shaderH = -1, shaderColor;

    // touch
    private int active = -1;
    private float downY, downVal;
    private boolean dragging;
    private final int slop;
    private long lastTapTime;
    private int lastTapBand = -1;
    private float activeP;           // 0..1 grow animation of the active thumb
    private long activeAt;
    private boolean releasing;

    EqGraphView(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        grid.setColor(FxStyle.GRID);
        grid.setStrokeWidth(Ui.dp(1));
        zero.setColor(0xFF3A3A3A);
        zero.setStrokeWidth(Ui.dp(1.25f));
        curve.setStyle(Paint.Style.STROKE);
        curve.setStrokeWidth(Ui.dp(2.75f));
        curve.setStrokeCap(Paint.Cap.ROUND);
        curve.setStrokeJoin(Paint.Join.ROUND);
        total.setStyle(Paint.Style.STROKE);
        total.setStrokeWidth(Ui.dp(1.5f));
        total.setPathEffect(new DashPathEffect(new float[] {Ui.dp(5), Ui.dp(4)}, 0));
        track.setColor(0xFF2C2C2C);
        track.setStrokeWidth(Ui.dp(2));
        track.setStrokeCap(Paint.Cap.ROUND);
        hole.setColor(FxStyle.CARD);
        label.setColor(Ui.TEXT_META);
        label.setTextSize(Ui.dp(11.5f));
        label.setTextAlign(Paint.Align.CENTER);
        value.setTextSize(Ui.dp(12));
        value.setTextAlign(Paint.Align.CENTER);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        scale.setColor(Ui.TEXT_DISABLED);
        scale.setTextSize(Ui.dp(9.5f));
        scale.setTextAlign(Paint.Align.LEFT);
        setHapticFeedbackEnabled(true);
    }

    void setListener(Listener l) { listener = l; }

    void setValues(float[] b, float bs, float tr) {
        System.arraycopy(b, 0, vals, 0, Eq.BANDS);
        bass = bs;
        treble = tr;
        invalidate();
    }

    void setOn(boolean v) { if (on != v) { on = v; shaderH = -1; invalidate(); } }

    boolean isDragging() { return dragging; }

    private int accent() { return on ? FxStyle.ACCENT : FxStyle.ACCENT_DIM; }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float left = Ui.dp(30), right = Ui.dp(10), top = Ui.dp(38), bottom = Ui.dp(34);
        plot.set(left, top, w - right, h - bottom);
        colW = plot.width() / Eq.BANDS;
        shaderH = -1;
    }

    private float y(float db) { return plot.top + (MAX - Math.max(-MAX, Math.min(MAX, db))) / (2 * MAX) * plot.height(); }
    private float x(int band) { return plot.left + colW * (band + 0.5f); }

    @Override protected void onDraw(Canvas c) {
        if (plot.height() <= 0) return;
        int acc = accent();
        if (shaderH != getHeight() || shaderColor != acc) {
            shaderH = getHeight();
            shaderColor = acc;
            int a = (acc & 0x00FFFFFF);
            fill.setShader(new LinearGradient(0, plot.top, 0, plot.bottom,
                    new int[] {a | 0x50000000, a | 0x08000000, a | 0x50000000}, new float[] {0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
        }

        // grid every 5 dB, scale on the left
        for (int db = -15; db <= 15; db += 5) {
            float yy = y(db);
            if (db == 0) c.drawLine(plot.left, yy, plot.right, yy, zero);
            else c.drawLine(plot.left, yy, plot.right, yy, grid);
            if (db % 15 == 0 || db == 0) {
                String s = db == 0 ? "0" : (db > 0 ? "+" + db : String.valueOf(db));
                c.drawText(s, Ui.dp(6), yy + Ui.dp(3.5f), scale);
            }
        }
        // band tracks
        for (int i = 0; i < Eq.BANDS; i++) {
            float xx = x(i);
            track.setColor(i == active ? 0xFF3E3E3E : 0xFF262626);
            c.drawLine(xx, plot.top, xx, plot.bottom, track);
        }

        // curve through the band points
        path.reset();
        fillPath.reset();
        float step = Ui.dp(2);
        boolean first = true;
        float x0 = x(0), x9 = x(Eq.BANDS - 1);
        for (float xx = plot.left; xx <= plot.right + 0.5f; xx += step) {
            float t = (Math.max(x0, Math.min(x9, xx)) - x0) / colW;    // band index
            float yy = y(Eq.interp(vals, t));
            if (first) { path.moveTo(xx, yy); fillPath.moveTo(xx, y(0)); fillPath.lineTo(xx, yy); first = false; }
            else { path.lineTo(xx, yy); fillPath.lineTo(xx, yy); }
        }
        fillPath.lineTo(plot.right, y(0));
        fillPath.close();
        c.drawPath(fillPath, fill);

        if (bass != 0 || treble != 0) {
            totalPath.reset();
            first = true;
            for (float xx = plot.left; xx <= plot.right + 0.5f; xx += step) {
                float t = (xx - x0) / colW;
                float hz = (float) (Eq.FREQS[0] * Math.pow(2, t));
                float yy = y(Eq.response(vals, bass, treble, hz));
                if (first) { totalPath.moveTo(xx, yy); first = false; } else totalPath.lineTo(xx, yy);
            }
            total.setColor((acc & 0x00FFFFFF) | 0xA0000000);
            c.save();
            c.clipRect(plot.left, plot.top - Ui.dp(2), plot.right, plot.bottom + Ui.dp(2));
            c.drawPath(totalPath, total);
            c.restore();
        }
        curve.setColor(acc);
        c.drawPath(path, curve);

        // thumbs and labels
        float ap = activeP();
        for (int i = 0; i < Eq.BANDS; i++) {
            float xx = x(i), yy = y(vals[i]);
            boolean act = i == active;
            float grow = act ? ap : 0f;
            if (grow > 0) {
                halo.setColor((acc & 0x00FFFFFF) | ((int) (0x40 * grow) << 24));
                c.drawCircle(xx, yy, Ui.dp(10) + Ui.dp(12) * grow, halo);
            }
            thumb.setColor(acc);
            c.drawCircle(xx, yy, Ui.dp(8) + Ui.dp(2) * grow, thumb);
            c.drawCircle(xx, yy, Ui.dp(3.5f) * (1 - grow), hole);

            value.setColor(act ? acc : (vals[i] == 0 ? Ui.TEXT_META : Ui.TEXT_PRIMARY));
            value.setTextSize(Ui.dp(12) + Ui.dp(2) * grow);
            c.drawText(FxStyle.db(vals[i]), xx, Ui.dp(22), value);
            label.setColor(act ? Ui.TEXT_PRIMARY : Ui.TEXT_META);
            c.drawText(Eq.LABELS[i], xx, getHeight() - Ui.dp(12), label);
        }
        if (releasing || (active >= 0 && ap < 1f)) postInvalidateOnAnimation();
    }

    private float activeP() {
        float t = Math.min(1f, (SystemClock.uptimeMillis() - activeAt) / 160f);
        float e = Ease.OUT_CUBIC.getInterpolation(t);
        if (releasing) {
            if (t >= 1f) { releasing = false; active = -1; return 0f; }
            return 1f - e;
        }
        return active >= 0 ? e : 0f;
    }

    // ---- touch ----

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (e.getX() < plot.left - Ui.dp(8) || colW <= 0) return false;
                int band = (int) Math.max(0, Math.min(Eq.BANDS - 1, (e.getX() - plot.left) / colW));
                long now = SystemClock.uptimeMillis();
                if (band == lastTapBand && now - lastTapTime < DOUBLE_TAP_MS) {
                    lastTapTime = 0;
                    if (listener != null) listener.onBandReset(band);
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    return true;
                }
                lastTapBand = band;
                lastTapTime = now;
                active = band;
                releasing = false;
                activeAt = now;
                downY = e.getY();
                downVal = vals[band];
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (active < 0 || releasing) return true;
                float dy = downY - e.getY();
                if (!dragging) {
                    if (Math.abs(dy) < slop) return true;
                    dragging = true;
                    lastTapTime = 0;
                    downY = e.getY();
                    dy = 0;
                    if (listener != null) listener.onDragState(true);
                }
                float v = downVal + dy / plot.height() * 2 * MAX;
                v = Math.max(-MAX, Math.min(MAX, v));
                if (Math.abs(v) < 0.35f) v = 0f;                     // a little pull towards 0 dB
                v = Math.round(v * 10f) / 10f;
                float old = vals[active];
                if (v != old) {
                    if ((old != 0 && v == 0) || (old < 0 && v > 0) || (old > 0 && v < 0)) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    vals[active] = v;
                    if (listener != null) listener.onBand(active, v);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (active >= 0) {
                    releasing = true;
                    activeAt = SystemClock.uptimeMillis();
                    if (dragging && listener != null) listener.onDragState(false);
                    dragging = false;
                    invalidate();
                }
                return true;
            default:
                return true;
        }
    }
}
