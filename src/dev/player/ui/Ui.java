package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/** Shared sizes and dark-theme colour tokens (spec section 1.5). */
public final class Ui {
    private Ui() {}

    public static float density = 3f;
    /** Debug only (A/B timing tests): 1 no row shadows, 2 no window/root background, 4 hide blur, 8 no nav elevation. */
    public static int debugFlags;

    /** Call once from the Activity before creating views. */
    public static void init(Context c) { density = c.getResources().getDisplayMetrics().density; }

    public static float dp(float v) { return v * density; }
    public static int dpi(float v) { return Math.round(v * density); }
    public static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics());
    }

    public static final int TEXT_PRIMARY = 0xFFFFFFFF;
    public static final int TEXT_SECONDARY = 0xFFAAAAAA;
    public static final int TEXT_META = 0xFF999999;
    public static final int TEXT_DISABLED = 0xFF5A5A5A;
    public static final int SURFACE = 0xFF222222;
    public static final int SURFACE_LIGHT = 0xFF333333;
    public static final int NAV_CARD = 0xFF181818;
    public static final int SEPARATOR = 0xFF2A2A2A;
    public static final int RIPPLE = 0x40FFFFFF;
    public static final int TEXT_PILL = 0xC0000000;
    public static final int NOW_PLAYING_ROW = 0xFF282828;
    public static final int NO_ART_BG = 0xFF121212;
    /** Full-screen panel background (settings, info pages). */
    public static final int PANEL_BG = 0xFF0C0C0C;
    /** Popup and modal card colour. */
    public static final int POPUP = 0xFF222222;
    /** "On" tint for toggles and active buttons. */
    public static final int ACCENT = 0xFFFFFFFF;
    /** Soft highlight behind active buttons. */
    public static final int ACTIVE_PILL = 0x2EFFFFFF;
    /** Warning text (missing file). */
    public static final int WARN = 0xFFFFB74D;

    /** Radii (spec 1.5). */
    public static final float R_POPUP = 24, R_TOAST = 32, R_PILL = 24, R_SMALL_LABEL = 16, R_MEDIUM = 28;

    /** A rounded rectangle of one colour (radius in dp). */
    public static GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    /** Ripple clipped to a rounded rect, over an optional background colour (0 = none). */
    public static RippleDrawable ripple(int bgColor, float radiusDp) {
        GradientDrawable mask = rounded(0xFFFFFFFF, radiusDp);
        Drawable content = bgColor == 0 ? null : rounded(bgColor, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), content, mask);
    }

    /** Press feedback: the view shrinks a little while held (100 ms in, 200 ms out). */
    public static void pressScale(View v, float to) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(to).scaleY(to).setDuration(100).setInterpolator(Ease.DECEL1).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1).scaleY(1).setDuration(200).setInterpolator(Ease.DECEL2).start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }
}
