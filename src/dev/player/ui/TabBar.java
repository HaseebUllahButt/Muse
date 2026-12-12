package dev.player.ui;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.player.R;
import java.util.function.IntConsumer;

/** Shared by the music and Huddle screens. */
public final class TabBar extends LinearLayout {
    public static final int HEIGHT_DP = 62;
    public static final int LIBRARY = 0, PLAYING = 1, HUDDLE = 2, SEARCH = 3;
    private static final String[] TITLES = {"Library", "Playing", "Huddle", "Search"};
    private static final int[] ICONS = {R.drawable.muse_library, R.drawable.muse_seek,
            R.drawable.ic_huddle, R.drawable.muse_search};
    private int selected = -1;

    public TabBar(Context c, int current, IntConsumer action) {
        super(c);
        Ui.init(c);
        setBackgroundColor(Palette.get(c).background);
        setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        for (int i = 0; i < TITLES.length; i++) {
            int index = i;
            TextView tab = new TextView(c);
            tab.setText(TITLES[i]);
            tab.setTextSize(12);
            tab.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
            tab.setSingleLine();
            tab.setIncludeFontPadding(false);
            tab.setTextColor(Ui.TEXT_PRIMARY);
            tab.setGravity(Gravity.CENTER);
            tab.setBackground(Ui.ripple(0, 18));
            android.graphics.drawable.Drawable icon = c.getDrawable(ICONS[i]);
            icon.setBounds(0, 0, Ui.dpi(23), Ui.dpi(23));
            tab.setCompoundDrawables(null, icon, null, null);
            tab.setCompoundDrawablePadding(Ui.dpi(5));
            tab.setOnClickListener(v -> action.accept(index));
            addView(tab, new LayoutParams(0, Ui.dpi(HEIGHT_DP), 1));
        }
        select(current);
    }

    public void select(int index) {
        if (selected == index) return;
        selected = index;
        for (int i = 0; i < getChildCount(); i++) {
            android.view.View tab = getChildAt(i);
            tab.setSelected(i == index);
            float alpha = i == index ? 1f : .58f;
            if (isShown() && isLaidOut()) tab.animate().alpha(alpha).setDuration(150).start();
            else tab.setAlpha(alpha);
        }
    }
}
