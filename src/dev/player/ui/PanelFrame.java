package dev.player.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Chrome for a full-screen panel: dark page, a top bar with a back arrow and a title, and a
 * scrolling body. It pads itself for the status and navigation bars.
 */
public class PanelFrame extends FrameLayout {
    private final LinearLayout bar;
    private final TextView title;
    private final ScrollView scroll;
    private final LinearLayout body;
    private int bottomInset;

    public PanelFrame(Context c, String titleText, Runnable onClose) {
        super(c);
        setBackgroundColor(Palette.get(c).background);
        setClickable(true); // keep touches off the views below

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dpi(4), 0, Ui.dpi(16), 0);
        ImageView back = new ImageView(c);
        back.setImageDrawable(Icons.make(c, Icons.BACK, Ui.TEXT_PRIMARY, 24));
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setBackground(Ui.ripple(0, 24));
        back.setContentDescription("Back");
        back.setOnClickListener(v -> { if (onClose != null) onClose.run(); });
        bar.addView(back, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        title = new TextView(c);
        title.setText(titleText);
        title.setTextColor(Ui.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dpi(8);
        bar.addView(title, tl);
        col.addView(bar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(64)));

        scroll = new ScrollView(c);
        scroll.setClipToPadding(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dpi(16), Ui.dpi(4), Ui.dpi(16), Ui.dpi(24));
        scroll.addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        setOnApplyWindowInsetsListener((v, in) -> {
            int top = dev.player.Compat.insets(in, dev.player.Compat.STATUS).top;
            bottomInset = dev.player.Compat.insets(in, dev.player.Compat.NAV).bottom;
            col.setPadding(0, top, 0, 0);
            scroll.setPadding(0, 0, 0, bottomInset);
            return in;
        });
    }

    /** The column that holds the page content. */
    public LinearLayout body() { return body; }

    /** The scroller around the body. */
    public ScrollView scroller() { return scroll; }

    /** Adds a view at the right end of the top bar. */
    public void addBarAction(View v) {
        bar.addView(v, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
    }

    /** Changes the title. */
    public void setTitle(String t) { title.setText(t); }
}
