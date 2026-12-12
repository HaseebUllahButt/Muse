package dev.player.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Top of a song-list page: a big title (up to two lines), one quiet info line and a row of pill buttons. */
public final class LibPageHeader extends LinearLayout {
    private final TextView title, info;
    private final LinearLayout buttons;

    public LibPageHeader(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(Ui.dpi(20), Ui.dpi(8), Ui.dpi(20), Ui.dpi(14));
        title = LibSheet.text(c, "", 30, Ui.TEXT_PRIMARY, true, 2);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 30);
        title.setLineSpacing(0, 0.95f);
        addView(title);
        info = LibSheet.text(c, "", 13, Ui.TEXT_SECONDARY, false, 2);
        LayoutParams ilp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Ui.dpi(4);
        addView(info, ilp);
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        buttons = new LinearLayout(c);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(buttons);
        LayoutParams blp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dpi(16);
        addView(hs, blp);
        hs.setVisibility(GONE);
        buttons.setTag(hs);
    }

    public void set(CharSequence t, CharSequence line) {
        title.setText(t);
        info.setText(line);
        info.setVisibility(line == null || line.length() == 0 ? GONE : VISIBLE);
    }

    public void setInfo(CharSequence line) {
        info.setText(line);
        info.setVisibility(line == null || line.length() == 0 ? GONE : VISIBLE);
    }

    /** Removes all buttons. */
    public void clearButtons() {
        buttons.removeAllViews();
        ((android.view.View) buttons.getTag()).setVisibility(GONE);
    }

    /** Adds a pill button with an icon; the first one is usually the filled "Play". */
    public TextView addButton(int iconType, String label, boolean filled, Runnable action) {
        TextView b = LibEmptyView.pill(getContext(), label, filled);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setPadding(Ui.dpi(18), 0, Ui.dpi(20), 0);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        if (iconType >= 0) {
            android.graphics.drawable.Drawable d = LibIcons.make(getContext(), iconType, filled ? 0xFF000000 : Ui.TEXT_PRIMARY, 18);
            b.setCompoundDrawablesRelative(d, null, null, null);
            b.setCompoundDrawablePadding(Ui.dpi(8));
        }
        Ui.pressScale(b, .95f);
        b.setOnClickListener(v -> action.run());
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(46));
        if (buttons.getChildCount() > 0) lp.leftMargin = Ui.dpi(10);
        buttons.addView(b, lp);
        ((android.view.View) buttons.getTag()).setVisibility(VISIBLE);
        return b;
    }
}
