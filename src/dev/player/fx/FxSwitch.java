package dev.player.fx;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.View;

import dev.player.ui.Ease;
import dev.player.ui.Ui;

/** A small on/off pill switch with a sliding knob. Tap to flip. */
final class FxSwitch extends View {
    interface Listener { void onSwitch(FxSwitch s, boolean on); }

    private boolean on;
    private float p;                 // 0 off .. 1 on, animated
    private ValueAnimator anim;
    private Listener listener;
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    FxSwitch(Context c) {
        super(c);
        knob.setShadowLayer(Ui.dp(2), 0, Ui.dp(1), 0x60000000);
        setOnClickListener(v -> {
            setChecked(!on, true);
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (listener != null) listener.onSwitch(this, on);
        });
    }

    void setListener(Listener l) { listener = l; }
    boolean isChecked() { return on; }

    void setChecked(boolean v, boolean animate) {
        if (v == on && (anim == null || !anim.isRunning())) { p = v ? 1 : 0; invalidate(); return; }
        on = v;
        if (anim != null) anim.cancel();
        if (!animate || !isAttachedToWindow()) { p = v ? 1 : 0; invalidate(); return; }
        anim = ValueAnimator.ofFloat(p, v ? 1 : 0);
        anim.setDuration(180);
        anim.setInterpolator(Ease.OUT_CUBIC);
        anim.addUpdateListener(a -> { p = (float) a.getAnimatedValue(); invalidate(); });
        anim.start();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(Ui.dpi(52), resolveSize(Ui.dpi(44), h));
    }

    @Override protected void onDraw(Canvas c) {
        float h = Ui.dp(26), w = Ui.dp(46);
        float left = (getWidth() - w) / 2, top = (getHeight() - h) / 2;
        r.set(left, top, left + w, top + h);
        track.setColor(blend(0xFF3A3A3A, FxStyle.ACCENT, p));
        c.drawRoundRect(r, h / 2, h / 2, track);
        float kr = h / 2 - Ui.dp(3);
        float kx = left + h / 2 + (w - h) * p;
        knob.setColor(blend(0xFFF2F2F2, 0xFF121212, p));
        c.drawCircle(kx, top + h / 2, kr, knob);
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }
}
