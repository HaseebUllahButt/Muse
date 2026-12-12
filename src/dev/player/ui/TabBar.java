package dev.player.ui;

import android.content.Context;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.function.IntConsumer;

import dev.player.R;

/** Shared by the music and Huddle screens. Keep the IDs stable for activity intents. */
public final class TabBar extends LinearLayout {
    public static final int HEIGHT_DP = 62;
    public static final int LIBRARY = 0, PLAYING = 1, HUDDLE = 2, SEARCH = 3, SOUND = 4;
    private static final int[] ORDER = {LIBRARY, SEARCH, PLAYING, SOUND, HUDDLE};
    private static final String[] TITLES = {"Library", "Playing", "Huddle", "Search", "Sound"};
    private static final int[] ICONS = {R.drawable.muse_library, R.drawable.muse_seek,
            R.drawable.ic_huddle, R.drawable.muse_search, R.drawable.muse_eq};
    private int selected = -1;

    public TabBar(Context c, int current, IntConsumer action) {
        super(c);
        Ui.init(c);
        setBackgroundColor(Palette.get(c).background);
        setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        for (int id : ORDER) {
            ImageView tab = new ImageView(c);
            tab.setContentDescription(TITLES[id]);
            tab.setTooltipText(TITLES[id]);
            tab.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int inset = Ui.dpi((HEIGHT_DP - (id == HUDDLE ? 30 : 24)) / 2);
            tab.setPadding(0, inset, 0, inset);
            tab.setImageResource(ICONS[id]);
            tab.setBackground(Ui.ripple(0, 18));
            tab.setOnClickListener(v -> action.accept(id));
            addView(tab, new LayoutParams(0, Ui.dpi(HEIGHT_DP), 1));
        }
        select(current);
    }

    public void select(int index) {
        if (selected == index) return;
        selected = index;
        for (int i = 0; i < ORDER.length; i++) {
            android.view.View tab = getChildAt(i);
            boolean active = ORDER[i] == index;
            tab.setSelected(active);
            float alpha = active ? 1f : .58f;
            if (isShown() && isLaidOut()) tab.animate().alpha(alpha).setDuration(150).start();
            else tab.setAlpha(alpha);
        }
    }
}
