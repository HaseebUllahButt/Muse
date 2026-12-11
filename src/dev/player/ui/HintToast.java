package dev.player.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/**
 * A small toast-like hint pill ("Shuffle on"). Add it to a FrameLayout; call show(). It pops in
 * (200 ms), stays about 1.4 s and fades out (250 ms). A new hint replaces the old one at once.
 */
public class HintToast extends TextView {
    private static final long IN_MS = 200, OUT_MS = 250, STAY_MS = 1400;
    private final Runnable hide = this::hideNow;

    public HintToast(Context c) {
        super(c);
        setTextColor(Ui.TEXT_PRIMARY);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        setTypeface(Typeface.DEFAULT_BOLD);
        setGravity(Gravity.CENTER_VERTICAL);
        setSingleLine(true);
        setPadding(Ui.dpi(18), Ui.dpi(10), Ui.dpi(20), Ui.dpi(10));
        setCompoundDrawablePadding(Ui.dpi(10));
        setBackground(Ui.rounded(0xF0262626, Ui.R_TOAST));
        setElevation(Ui.dp(8));
        setAlpha(0f);
        setVisibility(GONE);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    /** Shows text with an optional icon (Icons type, or -1). */
    public void show(String text, int icon) {
        removeCallbacks(hide);
        setText(text);
        setCompoundDrawablesRelative(icon >= 0 ? Icons.make(getContext(), icon, Ui.TEXT_PRIMARY, 20) : null, null, null, null);
        setVisibility(VISIBLE);
        animate().cancel();
        if (getAlpha() < 0.5f) {
            setScaleX(0.9f);
            setScaleY(0.9f);
            setTranslationY(Ui.dp(8));
        }
        animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0).setDuration(IN_MS)
                .setInterpolator(Ease.DECEL2).withEndAction(null).start();
        postDelayed(hide, STAY_MS + IN_MS);
    }

    /** Hides it now (with the fade). */
    public void hideNow() {
        removeCallbacks(hide);
        if (getVisibility() != VISIBLE) return;
        animate().cancel();
        animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(OUT_MS).setInterpolator(Ease.DECEL1)
                .withEndAction(() -> setVisibility(GONE)).start();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(hide);
        super.onDetachedFromWindow();
    }
}
