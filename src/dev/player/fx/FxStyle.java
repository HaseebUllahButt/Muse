package dev.player.fx;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

import dev.player.ui.Ui;

/** Colours and small view helpers shared by the EQ screen and the sleep timer dialog. */
final class FxStyle {
    private FxStyle() {}

    /** Warm amber accent used for active values. */
    static final int ACCENT = 0xFFFFA040;
    static final int ACCENT_DIM = 0xFF7A7A7A;
    static final int BG = 0xFF0E0E0E;
    static final int CARD = 0xFF181818;
    static final int CARD_HI = 0xFF232323;
    static final int CHIP = 0xFF262626;
    static final int GRID = 0xFF262626;
    static final int DANGER = 0xFFFF6B5E;

    static GradientDrawable round(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Ui.dp(radiusDp));
        return d;
    }

    static GradientDrawable outline(int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0);
        d.setStroke(Math.max(1, Ui.dpi(1.25f)), stroke);
        d.setCornerRadius(Ui.dp(radiusDp));
        return d;
    }

    /** Background with a ripple on press. */
    static Drawable pressable(Drawable bg, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), bg, round(0xFFFFFFFF, radiusDp));
    }

    static TextView text(Context c, float sizeDp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** A rounded pill button. */
    static TextView chip(Context c, String label) {
        TextView t = text(c, 14, Ui.TEXT_PRIMARY, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(Ui.dpi(16), 0, Ui.dpi(16), 0);
        t.setMinHeight(Ui.dpi(38));
        t.setBackground(pressable(round(CHIP, 19), 19));
        return t;
    }

    static void setChipSelected(TextView t, boolean on) {
        t.setBackground(pressable(on ? round(ACCENT, 19) : round(CHIP, 19), 19));
        t.setTextColor(on ? 0xFF1A1A1A : Ui.TEXT_PRIMARY);
    }

    /** "+3.5", "0", "-12". */
    static String db(float v) {
        float r = Math.round(v * 10f) / 10f;
        if (r == 0f) return "0";
        String s = r == (int) r ? String.valueOf((int) r) : String.valueOf(r);
        return r > 0 ? "+" + s : s;
    }
}
