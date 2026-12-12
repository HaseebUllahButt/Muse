package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;

import dev.player.Prefs;

/** Colors for the player and its panels. Album art keeps its original colors. */
public enum Palette {
    CLASSIC(0xFF000000, Ui.TEXT_PRIMARY, Ui.TEXT_SECONDARY, Ui.NAV_CARD),
    ONYX(0xFF070708, 0xFFFAFAFA, 0xFFB6B6B6, 0xFF151516);

    public final int background, text, secondary, surface;

    Palette(int background, int text, int secondary, int surface) {
        this.background = background;
        this.text = text;
        this.secondary = secondary;
        this.surface = surface;
    }

    public static Palette get(Context c) {
        return Prefs.bool(c, Prefs.ONYX, false) ? ONYX : CLASSIC;
    }

    public RippleDrawable control(boolean primary) {
        if (this == CLASSIC) return Ui.ripple(primary ? Ui.ACCENT : surface, primary ? 36 : 22);
        int[] colors = primary ? new int[]{0xFFFFFFFF, 0xFFDEDEE0} : new int[]{0xFF1B1B1D, surface};
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        fill.setCornerRadius(Ui.dp(primary ? 36 : 22));
        if (!primary) fill.setStroke(1, 0x18FFFFFF);
        return new RippleDrawable(ColorStateList.valueOf(primary ? 0x33000000 : Ui.RIPPLE), fill, null);
    }
}
