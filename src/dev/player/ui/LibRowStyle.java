package dev.player.ui;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;

/** Shared sizes, paints and now-playing state for every row of one LibraryListView (spec 6.3). Built once per list. */
final class LibRowStyle {
    static final int TYPE_NORMAL = 0, TYPE_SMALL = 1, TYPE_TEXT = 2, TYPE_HEADER = 3, TYPE_GRID = 4, TYPE_COUNT = 5;

    final Context ctx;
    final int hNormal = Ui.dpi(96), hSmall = Ui.dpi(56), hText = Ui.dpi(64), hHeader = Ui.dpi(32);

    // normal row
    final float artNormal = Ui.dp(80), artLeftNormal = Ui.dp(12), artGapNormal = Ui.dp(20), metaTop = Ui.dp(5);
    // small row
    final float artSmall = Ui.dp(32), artLeftSmall = Ui.dp(16), metaRightSmall = Ui.dp(28);
    /** [proposed] Text gap after the 32 dp art in small rows. */
    final float artGapSmall = Ui.dp(16);
    /** [proposed] Text start for text-only and header rows. */
    final float textOnlyLeft = Ui.dp(20);
    /** [proposed] Right text limit so text clears the fast-scroll bar. */
    final float textRight = Ui.dp(28);
    final float numW;

    final float rTrack = Ui.dp(18), rAlbum = Ui.dp(8), rSmall = Ui.dp(8);

    // now-playing background
    final float npLeft = Ui.dp(4), npTopBottom = Ui.dp(1), npRight = Ui.dp(14), npRadius = Ui.dp(28);

    final TextPaint title = text(16.5f * 0.9f, true, Ui.TEXT_PRIMARY);
    final TextPaint sub = text(14.5f * 0.9f, false, Ui.TEXT_SECONDARY);
    final TextPaint meta = text(11f * 0.9f, true, Ui.TEXT_META);
    final TextPaint titleS = text(16.5f * 0.85f, true, Ui.TEXT_PRIMARY);
    final TextPaint subS = text(14.5f * 0.85f, false, Ui.TEXT_SECONDARY);
    final TextPaint metaS = text(11f * 0.85f, true, Ui.TEXT_META);
    final TextPaint num = text(14.5f * 0.85f, false, Ui.TEXT_META);
    /** [proposed] Section separator text. */
    final TextPaint header = text(13f, true, Ui.TEXT_SECONDARY);

    final Paint np = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint noArt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.util.SparseArray<android.graphics.drawable.Drawable> placeholders = new android.util.SparseArray<>();

    // grid cells (album grid): [proposed] sizes, the spec has no grid
    final float gridPad = Ui.dp(14), gridGap = Ui.dp(14), gridR = Ui.dp(20), gridTextTop = Ui.dp(10),
            gridTop = Ui.dp(4), gridBottom = Ui.dp(14);
    final TextPaint titleG = text(14.5f, true, Ui.TEXT_PRIMARY);
    final TextPaint subG = text(12.5f, false, Ui.TEXT_SECONDARY);
    /** List width, set by the list; grid row height depends on it. */
    int listWidth;

    // selection and drag
    /** True while the list is in multi-select mode (rows draw a check badge). */
    boolean selecting;
    final float handleW = Ui.dp(48);
    final Paint checkedBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint badgeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint badgeRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    final android.graphics.drawable.Drawable checkIcon, handleIcon;

    Object npKey, npPrevKey;
    float npT = 1f;

    LibRowStyle(Context c) {
        ctx = c;
        numW = Ui.sp(c, 28);
        num.setTextAlign(Paint.Align.CENTER);
        np.setColor(Ui.NOW_PLAYING_ROW);
        noArt.setColor(Ui.NO_ART_BG);
        shadow.setColor(Ui.NO_ART_BG);
        // elevation 2 dp, drawn as a soft shadow (hardware-accelerated shadow layers work on API 28+)
        shadow.setShadowLayer(Ui.dp(2), 0, Ui.dp(1), 0x66000000);
        checkedBg.setColor(0xFF34343A);
        badgeFill.setColor(Ui.TEXT_PRIMARY);
        badgeRing.setStyle(Paint.Style.STROKE);
        badgeRing.setStrokeWidth(Ui.dp(2));
        badgeRing.setColor(0xDDFFFFFF);
        checkIcon = LibIcons.make(c, LibIcons.CHECK, 0xFF000000, 16);
        handleIcon = LibIcons.make(c, LibIcons.DRAG, Ui.TEXT_SECONDARY, 24);
    }

    /** Art size of a grid cell for the current list width. */
    float gridArt() {
        float w = listWidth > 0 ? listWidth : Ui.dp(360);
        return Math.max(Ui.dp(60), (w - 2 * gridPad - gridGap) / 2f);
    }

    int gridHeight() {
        float h = gridTop + gridArt() + gridTextTop + (titleG.descent() - titleG.ascent())
                + (subG.descent() - subG.ascent()) + gridBottom;
        return Math.round(h);
    }

    private static TextPaint text(float sizeDp, boolean bold, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(Ui.dp(sizeDp));
        p.setColor(color);
        if (bold) p.setTypeface(Typeface.DEFAULT_BOLD);
        return p;
    }

    int heightOf(int type) {
        switch (type) {
            case TYPE_SMALL: return hSmall;
            case TYPE_TEXT: return hText;
            case TYPE_HEADER: return hHeader;
            case TYPE_GRID: return gridHeight();
            default: return hNormal;
        }
    }

    float artSizeOf(int type) {
        return type == TYPE_SMALL ? artSmall : type == TYPE_GRID ? gridArt() : artNormal;
    }

    android.graphics.drawable.Drawable placeholder(int icon) {
        android.graphics.drawable.Drawable d = placeholders.get(icon);
        if (d == null) placeholders.put(icon, d = LibIcons.make(ctx, icon, Ui.TEXT_DISABLED, 24));
        return d;
    }

    /** Now-playing background strength (0..1) for a row id. */
    float npAlpha(Object id) {
        if (id == null) return 0;
        if (id.equals(npKey)) return npT;
        if (id.equals(npPrevKey)) return 1f - npT;
        return 0;
    }
}
