package dev.player.ui;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Our own dark popup menu, drawn inside the app's root layout so it can animate (spec 3.5:
 * popups enter in 350 ms, exit in 200 ms; radius 24, elevation 8). Tap outside or system back closes it.
 */
public class DarkMenu extends FrameLayout {
    private static final long IN_MS = 350, OUT_MS = 200;

    private final LinearLayout card;
    private Runnable onDismissed;
    private boolean closing;
    private float pivotX, pivotY;

    public DarkMenu(Context c) {
        super(c);
        setClickable(true);
        setOnClickListener(v -> dismiss());
        setBackgroundColor(0x33000000);
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(Ui.POPUP, Ui.R_POPUP));
        card.setElevation(Ui.dp(8));
        card.setClipToOutline(true);
        card.setPadding(0, Ui.dpi(8), 0, Ui.dpi(8));
        card.setClickable(true); // taps on the card padding do not close the menu
        addView(card, new LayoutParams(Ui.dpi(248), LayoutParams.WRAP_CONTENT));
    }

    /** Adds a header with a title and an optional second line (e.g. the track). */
    public DarkMenu header(String title, String sub) {
        LinearLayout h = new LinearLayout(getContext());
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(Ui.dpi(20), Ui.dpi(8), Ui.dpi(20), Ui.dpi(10));
        TextView t = text(title, 15, Ui.TEXT_PRIMARY, true);
        h.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = text(sub, 13, Ui.TEXT_SECONDARY, false);
            h.addView(s);
        }
        card.addView(h);
        View sep = new View(getContext());
        sep.setBackgroundColor(Ui.SEPARATOR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dpi(1)));
        lp.bottomMargin = Ui.dpi(6);
        card.addView(sep, lp);
        return this;
    }

    /** Adds a row. */
    public DarkMenu item(int icon, String label, Runnable action) { return item(icon, label, null, action); }

    /** Adds a row with a short trailing text (e.g. "On", "12:00"). */
    public DarkMenu item(int icon, String label, String trailing, Runnable action) {
        Context c = getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dpi(20), 0, Ui.dpi(20), 0);
        row.setBackground(Ui.ripple(0, 0));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(Icons.make(c, icon, Ui.TEXT_PRIMARY, 22));
        row.addView(iv, new LinearLayout.LayoutParams(Ui.dpi(22), Ui.dpi(22)));
        TextView t = text(label, 15, Ui.TEXT_PRIMARY, false);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dpi(16);
        row.addView(t, tl);
        if (trailing != null) {
            TextView tr = text(trailing, 13, Ui.TEXT_SECONDARY, false);
            row.addView(tr);
        }
        row.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            dismiss();
            if (action != null) action.run();
        });
        card.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(48)));
        return this;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /**
     * Shows the menu inside host (a full-size FrameLayout), next to anchor (in host coordinates).
     * It opens above the anchor when there is room, else below; right edges line up.
     */
    public void show(ViewGroup host, Rect anchor, Runnable onDismissed) {
        this.onDismissed = onDismissed;
        host.addView(this, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int hw = host.getWidth(), hh = host.getHeight();
        card.measure(MeasureSpec.makeMeasureSpec(Ui.dpi(248), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(hh, MeasureSpec.AT_MOST));
        int cw = card.getMeasuredWidth(), ch = card.getMeasuredHeight(), m = Ui.dpi(8);
        int x = Math.max(m, Math.min(hw - cw - m, anchor.right - cw));
        boolean above = anchor.top - ch - m >= Ui.dpi(32);
        int y = above ? anchor.top - ch - m : Math.min(hh - ch - m, anchor.bottom + m);
        LayoutParams lp = (LayoutParams) card.getLayoutParams();
        lp.leftMargin = x;
        lp.topMargin = Math.max(m, y);
        card.setLayoutParams(lp);
        pivotX = Math.max(0, Math.min(cw, anchor.centerX() - x));
        pivotY = above ? ch : 0;
        card.setPivotX(pivotX);
        card.setPivotY(pivotY);
        card.setAlpha(0f);
        card.setScaleX(0.85f);
        card.setScaleY(0.85f);
        setAlpha(0f);
        animate().alpha(1f).setDuration(IN_MS).setInterpolator(Ease.DECEL2).start();
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(IN_MS).setInterpolator(Ease.DECEL2).start();
    }

    /** True until dismiss() starts. */
    public boolean isShowing() { return getParent() != null && !closing; }

    /** Closes with the 200 ms exit. */
    public void dismiss() {
        if (closing || getParent() == null) return;
        closing = true;
        animate().alpha(0f).setDuration(OUT_MS).setInterpolator(Ease.DECEL1).start();
        card.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(OUT_MS).setInterpolator(Ease.DECEL1)
                .withEndAction(() -> {
                    ViewGroup p = (ViewGroup) getParent();
                    if (p != null) p.removeView(this);
                    if (onDismissed != null) onDismissed.run();
                }).start();
    }
}
