package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Library home: big title, a search bar, a strip of the newest songs with art, and two-column tiles for the
 * sections. An optional message (no permission, loading, no music) replaces the strip and tiles.
 */
public final class LibHomeHeader extends LinearLayout {
    /** One card of the strip. */
    public static final class Card {
        public final String title, subtitle;
        public final Object artKey;
        public final Runnable click, longClick;
        public Card(String title, String subtitle, Object artKey, Runnable click, Runnable longClick) {
            this.title = title; this.subtitle = subtitle; this.artKey = artKey; this.click = click; this.longClick = longClick;
        }
    }

    private final TextView title, sub;
    private final LinearLayout search;
    private final TextView stripLabel;
    private final HorizontalScrollView stripScroll;
    private final LinearLayout strip, tiles;
    private final LibEmptyView message;
    private final TextView footer;
    private LinearLayout tileRow;

    public LibHomeHeader(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(0, Ui.dpi(8), 0, Ui.dpi(24));
        title = LibSheet.text(c, "Library", 30, Ui.TEXT_PRIMARY, true, 1);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 30);
        title.setPadding(Ui.dpi(20), 0, Ui.dpi(20), 0);
        addView(title);
        sub = LibSheet.text(c, "", 13, Ui.TEXT_SECONDARY, false, 1);
        sub.setPadding(Ui.dpi(20), Ui.dpi(4), Ui.dpi(20), 0);
        addView(sub);

        search = new LinearLayout(c);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(Ui.dpi(18), 0, Ui.dpi(18), 0);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setCornerRadius(Ui.dp(24));
        sbg.setColor(Ui.SURFACE);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(24));
        mask.setColor(0xFFFFFFFF);
        search.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), sbg, mask));
        ImageView si = new ImageView(c);
        si.setImageDrawable(Icons.make(c, Icons.SEARCH, Ui.TEXT_SECONDARY, 22));
        search.addView(si, new LayoutParams(Ui.dpi(22), Ui.dpi(22)));
        TextView hint = LibSheet.text(c, "Search songs, folders, playlists", 15, Ui.TEXT_META, false, 1);
        hint.setPadding(Ui.dpi(14), 0, 0, 0);
        search.addView(hint);
        LayoutParams slp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(50));
        slp.setMargins(Ui.dpi(16), Ui.dpi(18), Ui.dpi(16), 0);
        addView(search, slp);

        stripLabel = label(c, "Recently added");
        addView(stripLabel);
        stripScroll = new HorizontalScrollView(c);
        stripScroll.setHorizontalScrollBarEnabled(false);
        stripScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        strip = new LinearLayout(c);
        strip.setPadding(Ui.dpi(14), 0, Ui.dpi(14), 0);
        stripScroll.addView(strip);
        addView(stripScroll);

        tiles = new LinearLayout(c);
        tiles.setOrientation(VERTICAL);
        tiles.setPadding(Ui.dpi(14), Ui.dpi(20), Ui.dpi(14), 0);
        addView(tiles);

        message = new LibEmptyView(c);
        message.setVisibility(GONE);
        addView(message);

        footer = LibSheet.text(c, "", 13, Ui.TEXT_META, false, 1);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Ui.dpi(20), 0, Ui.dpi(20), 0);
        footer.setCompoundDrawablesRelative(LibIcons.make(c, Icons.FOLDER, Ui.TEXT_META, 16), null,
                LibIcons.make(c, LibIcons.CHEVRON, Ui.TEXT_META, 16), null);
        footer.setCompoundDrawablePadding(Ui.dpi(10));
        GradientDrawable fm = new GradientDrawable();
        fm.setColor(0xFFFFFFFF);
        footer.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, fm));
        LayoutParams flp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(48));
        flp.topMargin = Ui.dpi(16);
        addView(footer, flp);
        footer.setVisibility(GONE);
    }

    /** Small link under the tiles (null text hides it). */
    public void setFooter(CharSequence text, Runnable click) {
        footer.setVisibility(text == null ? GONE : VISIBLE);
        footer.setText(text);
        footer.setOnClickListener(click == null ? null : v -> click.run());
    }

    private static TextView label(Context c, String t) {
        TextView v = LibSheet.text(c, t, 17, Ui.TEXT_PRIMARY, true, 1);
        v.setPadding(Ui.dpi(20), Ui.dpi(26), Ui.dpi(20), Ui.dpi(12));
        return v;
    }

    public void setSubtitle(CharSequence s) { sub.setText(s); sub.setVisibility(s == null || s.length() == 0 ? GONE : VISIBLE); }

    public void setOnSearch(Runnable r) { search.setOnClickListener(v -> r.run()); }

    /** Shows a message instead of the strip and tiles (iconType -1 = spinner); null title hides it. */
    public void setMessage(int iconType, CharSequence t, CharSequence msg, CharSequence button, Runnable action) {
        boolean on = t != null;
        message.setVisibility(on ? VISIBLE : GONE);
        if (on) message.set(iconType, t, msg, button, action);
        tiles.setVisibility(on ? GONE : VISIBLE);
        if (on) footer.setVisibility(GONE);
        search.setVisibility(on ? GONE : VISIBLE);
        if (on) { stripLabel.setVisibility(GONE); stripScroll.setVisibility(GONE); }
    }

    /** Fills the strip of newest songs; an empty list hides it. */
    public void setStrip(List<Card> cards, LibraryListView.ArtLoader loader) {
        strip.removeAllViews();
        boolean show = !cards.isEmpty();
        stripLabel.setVisibility(show ? VISIBLE : GONE);
        stripScroll.setVisibility(show ? VISIBLE : GONE);
        int artPx = Ui.dpi(128);
        for (Card card : cards) {
            LinearLayout v = new LinearLayout(getContext());
            v.setOrientation(VERTICAL);
            v.setPadding(Ui.dpi(6), 0, Ui.dpi(6), 0);
            ImageView art = new ImageView(getContext());
            art.setScaleType(ImageView.ScaleType.CENTER);
            GradientDrawable ph = new GradientDrawable();
            ph.setCornerRadius(Ui.dp(18));
            ph.setColor(Ui.NO_ART_BG);
            art.setBackground(ph);
            art.setImageDrawable(Icons.make(getContext(), Icons.SONG, Ui.TEXT_DISABLED, 36));
            art.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(18)); }
            });
            art.setClipToOutline(true);
            GradientDrawable fg = new GradientDrawable();
            fg.setCornerRadius(Ui.dp(18));
            fg.setColor(0xFFFFFFFF);
            art.setForeground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, fg));
            v.addView(art, new LayoutParams(artPx, artPx));
            TextView t = LibSheet.text(getContext(), card.title, 13.5f, Ui.TEXT_PRIMARY, true, 1);
            t.setPadding(Ui.dpi(2), Ui.dpi(8), Ui.dpi(2), 0);
            v.addView(t, new LayoutParams(artPx, LayoutParams.WRAP_CONTENT));
            TextView s = LibSheet.text(getContext(), card.subtitle, 12.5f, Ui.TEXT_SECONDARY, false, 1);
            s.setPadding(Ui.dpi(2), Ui.dpi(1), Ui.dpi(2), 0);
            v.addView(s, new LayoutParams(artPx, LayoutParams.WRAP_CONTENT));
            art.setOnClickListener(x -> card.click.run());
            art.setOnLongClickListener(x -> {
                x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (card.longClick != null) card.longClick.run();
                return true;
            });
            strip.addView(v);
            if (loader != null && card.artKey != null) {
                loader.load(card.artKey, artPx, b -> art.post(() -> setArt(art, b)));
            }
        }
    }

    private static void setArt(ImageView v, Bitmap b) {
        if (b == null) return;
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setImageBitmap(b);
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(200).start();
    }

    /** Removes all tiles. */
    public void clearTiles() { tiles.removeAllViews(); tileRow = null; }

    /** Adds a tile (icon on top, name and count below); tiles fill two columns. */
    public void addTile(int iconType, String name, String count, Runnable click) {
        Context c = getContext();
        if (tileRow == null || tileRow.getChildCount() == 2) {
            tileRow = new LinearLayout(c);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(96));
            if (tiles.getChildCount() > 0) lp.topMargin = Ui.dpi(10);
            tiles.addView(tileRow, lp);
        }
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(VERTICAL);
        t.setPadding(Ui.dpi(16), Ui.dpi(16), Ui.dpi(12), Ui.dpi(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(20));
        bg.setColor(0xFF171717);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(20));
        mask.setColor(0xFFFFFFFF);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), bg, mask));
        ImageView i = new ImageView(c);
        i.setImageDrawable(LibIcons.make(c, iconType, Ui.TEXT_PRIMARY, 24));
        t.addView(i, new LayoutParams(Ui.dpi(24), Ui.dpi(24)));
        View gap = new View(c);
        t.addView(gap, new LayoutParams(1, 0, 1f));
        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.BOTTOM);
        TextView nm = LibSheet.text(c, name, 15, Ui.TEXT_PRIMARY, true, 1);
        line.addView(nm, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView cnt = LibSheet.text(c, count, 12.5f, Ui.TEXT_META, false, 1);
        cnt.setPadding(Ui.dpi(6), 0, 0, Ui.dpi(1));
        cnt.setVisibility(count == null || count.isEmpty() ? GONE : VISIBLE);
        line.addView(cnt);
        t.addView(line, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        t.setOnClickListener(v -> click.run());
        LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        if (tileRow.getChildCount() == 1) lp.leftMargin = Ui.dpi(10);
        tileRow.addView(t, lp);
    }

    /** Keeps an odd last tile at half width. */
    public void finishTiles() {
        if (tileRow != null && tileRow.getChildCount() == 1) {
            View spacer = new View(getContext());
            LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
            lp.leftMargin = Ui.dpi(10);
            tileRow.addView(spacer, lp);
        }
    }
}
