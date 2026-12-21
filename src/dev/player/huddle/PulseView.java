package dev.player.huddle;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** Rings that spread from an icon or a letter while the phone searches or connects. Still when idle. */
final class PulseView extends View {
    private static final long PERIOD_MS = 3000, FRAME_MS = 33;
    private static final int RINGS = 3;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), disc = new Paint(Paint.ANTI_ALIAS_FLAG),
            ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final Drawable icon;
    private final String letter;
    private final boolean active;

    PulseView(Context c, int icon, String letter, boolean active) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        this.icon = icon == 0 ? null : c.getDrawable(icon).mutate();
        this.letter = letter;
        this.active = active;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.5f * dp);
        ring.setColor(0xFFFFFFFF);
        disc.setColor(0xFF222222);
        ink.setColor(0xFFFFFFFF);
        ink.setTypeface(Typeface.DEFAULT_BOLD);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTextSize(24 * dp);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas c) {
        float x = getWidth() / 2f, y = getHeight() / 2f, inner = 30 * dp;
        float outer = Math.min(x, y) - ring.getStrokeWidth();
        boolean moving = active && ValueAnimator.areAnimatorsEnabled();
        // One shared clock: a redrawn screen continues the same wave instead of starting again.
        float phase = moving ? SystemClock.uptimeMillis() % PERIOD_MS / (float) PERIOD_MS : 0.25f;
        if (active) for (int i = 0; i < RINGS; i++) {
            float t = (phase + i / (float) RINGS) % 1f;
            ring.setAlpha(Math.round(110 * (1 - t) * Math.min(1, t * 8)));
            c.drawCircle(x, y, inner + (outer - inner) * t, ring);
        }
        c.drawCircle(x, y, inner, disc);
        if (icon != null) {
            int half = Math.round(14 * dp);
            icon.setAlpha(active ? 255 : 130);
            icon.setBounds(Math.round(x) - half, Math.round(y) - half, Math.round(x) + half, Math.round(y) + half);
            icon.draw(c);
        } else c.drawText(letter, x, y - (ink.ascent() + ink.descent()) / 2, ink);
        if (moving) postInvalidateDelayed(FRAME_MS);
    }
}
