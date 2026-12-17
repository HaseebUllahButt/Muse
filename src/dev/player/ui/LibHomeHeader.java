package dev.player.ui;

import android.content.Context;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;


/** Library home with a compact title, settings and section list. */
public final class LibHomeHeader extends LinearLayout {
    private final ImageView gear, rescan;
    private final LinearLayout tiles;
    private final LibEmptyView message;

    public LibHomeHeader(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(0, Ui.dpi(8), 0, Ui.dpi(24));
        LinearLayout heading = new LinearLayout(c);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(Ui.dpi(22), 0, Ui.dpi(10), 0);
        TextView title = LibSheet.text(c, "Library", 26, Ui.TEXT_PRIMARY, true, 1);
        title.setLetterSpacing(-.025f);
        title.setIncludeFontPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        heading.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        rescan = action(heading, "Rescan music folders");
        rescan.setImageDrawable(Icons.make(c, Icons.REFRESH, Ui.TEXT_PRIMARY, 23));
        gear = action(heading, "Settings");
        gear.setImageResource(dev.player.R.drawable.muse_settings);
        addView(heading);

        tiles = new LinearLayout(c);
        tiles.setOrientation(VERTICAL);
        tiles.setPadding(Ui.dpi(14), Ui.dpi(12), Ui.dpi(14), 0);
        addView(tiles);

        message = new LibEmptyView(c);
        message.setVisibility(GONE);
        addView(message);
    }

    private ImageView action(LinearLayout heading, String label) {
        ImageView button = new android.widget.ImageButton(getContext());
        button.setPadding(0, 0, 0, 0);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setBackground(Ui.ripple(0, 24));
        Ui.pressScale(button, .92f);
        heading.addView(button, new LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        return button;
    }

    public void setActions(Runnable settings, Runnable menu, Runnable scan) {
        rescan.setOnClickListener(v -> scan.run());
        gear.setOnClickListener(v -> settings.run());
        gear.setOnLongClickListener(v -> { menu.run(); return true; });
    }

    public void showRescan(boolean show) { rescan.setVisibility(show ? VISIBLE : GONE); }

    /** Shows a message instead of the strip and tiles (iconType -1 = spinner); null title hides it. */
    public void setMessage(int iconType, CharSequence t, CharSequence msg, CharSequence button, Runnable action) {
        boolean on = t != null;
        message.setVisibility(on ? VISIBLE : GONE);
        if (on) message.set(iconType, t, msg, button, action);
        tiles.setVisibility(on ? GONE : VISIBLE);
    }

    /** Removes all tiles. */
    public void clearTiles() { tiles.removeAllViews(); }

    /** Adds one row to the section list: icon, name and count on the right (Poweramp-style list, no grid). */
    public void addTile(int iconType, String name, String count, Runnable click) {
        Context c = getContext();
        LinearLayout t = new LinearLayout(c);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(Ui.dpi(9), 0, Ui.dpi(14), 0);
        t.setBackground(Ui.ripple(0, 13));
        ImageView i = new ImageView(c);
        int resource = switch (iconType) {
            case LibIcons.RECENT_ADDED -> dev.player.R.drawable.muse_new;
            case Icons.PEOPLE -> dev.player.R.drawable.muse_shared;
            case Icons.SONG -> dev.player.R.drawable.muse_music;
            case Icons.PLAYLIST -> dev.player.R.drawable.muse_playlist;
            case LibIcons.HEART -> dev.player.R.drawable.muse_heart;
            case Icons.FOLDER -> dev.player.R.drawable.muse_folder;
            case LibIcons.HISTORY -> dev.player.R.drawable.muse_history;
            default -> dev.player.R.drawable.muse_queue;
        };
        i.setImageResource(resource);
        t.addView(i, new LayoutParams(Ui.dpi(24), Ui.dpi(24)));
        TextView nm = LibSheet.text(c, name, 17, Ui.TEXT_PRIMARY, false, 1);
        nm.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        LayoutParams nlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = Ui.dpi(14);
        t.addView(nm, nlp);
        TextView cnt = LibSheet.text(c, count, 14, Ui.TEXT_SECONDARY, false, 1);
        cnt.setVisibility(count == null || count.isEmpty() ? GONE : VISIBLE);
        t.addView(cnt);
        ImageView arrow = new ImageView(c);
        arrow.setImageResource(dev.player.R.drawable.muse_arrow);
        arrow.setAlpha(.5f);
        LayoutParams end = new LayoutParams(Ui.dpi(14), Ui.dpi(14));
        end.leftMargin = Ui.dpi(14);
        t.addView(arrow, end);
        t.setOnClickListener(v -> click.run());
        tiles.addView(t, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(60)));
    }

}
