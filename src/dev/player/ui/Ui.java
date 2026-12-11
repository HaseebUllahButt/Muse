package dev.player.ui;

import android.content.Context;
import android.util.TypedValue;

/** Shared sizes and dark-theme colour tokens (spec section 1.5). */
public final class Ui {
    private Ui() {}

    public static float density = 3f;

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
}
