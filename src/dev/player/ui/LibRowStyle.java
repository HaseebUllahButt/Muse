package dev.player.ui;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;

/** Shared sizes, paints and now-playing state for every row of one LibraryListView (spec 6.3). Built once per list. */
final class LibRowStyle {
    static final int TYPE_NORMAL = 0, TYPE_SMALL = 1, TYPE_TEXT = 2, TYPE_HEADER = 3, TYPE_COUNT = 4;

    final Context ctx;
    final int hNormal, hSmall, hText, hHeader;

    final float artNormal = Ui.dp(58), artLeftNormal = Ui.dp(18), artGapNormal = Ui.dp(13);
    final float artSmall = Ui.dp(36), artLeftSmall = Ui.dp(18), metaRightSmall = Ui.dp(26);
    final float artGapSmall = Ui.dp(14), textOnlyLeft = Ui.dp(18), textRight = Ui.dp(26);
    final float lineGap = Ui.dp(4), numW;
    final float rTrack = Ui.dp(12), rAlbum = Ui.dp(11), rSmall = Ui.dp(9);
    final float npLeft = Ui.dp(8), npTopBottom = Ui.dp(2), npRight = Ui.dp(8), npRadius = Ui.dp(18);
    final TextPaint title, sub, meta, titleS, subS, metaS, num, header;
    final float separatorWidth;
    static final String SEPARATOR = "  ·  ";

    final Paint np = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint noArt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.util.SparseArray<android.graphics.drawable.Drawable> placeholders = new android.util.SparseArray<>();

    // drag handle
    final float handleW = Ui.dp(48);
    final android.graphics.drawable.Drawable handleIcon;

    Object npKey, npPrevKey;
    float npT = 1f;

    LibRowStyle(Context c) {
        ctx = c;
        title = text(18, true, Ui.TEXT_PRIMARY);
        title.setLetterSpacing(-.018f);
        sub = text(14, false, Ui.TEXT_SECONDARY);
        meta = text(13, false, Ui.TEXT_META);
        meta.setFontFeatureSettings("tnum");
        separatorWidth = meta.measureText(SEPARATOR);
        titleS = text(16, true, Ui.TEXT_PRIMARY);
        subS = text(13, false, Ui.TEXT_SECONDARY);
        metaS = text(13, false, Ui.TEXT_META);
        num = text(13, false, Ui.TEXT_META);
        header = text(14, true, Ui.TEXT_SECONDARY);
        hNormal = rowHeight(80, title, sub);
        hSmall = rowHeight(60, titleS, subS);
        hText = rowHeight(64, title, sub);
        hHeader = Math.max(Ui.dpi(36), (int) Math.ceil(header.getFontSpacing() + Ui.dp(8)));
        numW = Ui.sp(c, 28);
        num.setTextAlign(Paint.Align.CENTER);
        np.setColor(0xFF1B1B1B);
        noArt.setColor(Ui.NO_ART_BG);
        shadow.setColor(Ui.NO_ART_BG);
        // elevation 2 dp, drawn as a soft shadow (hardware-accelerated shadow layers work on API 28+)
        shadow.setShadowLayer(Ui.dp(2), 0, Ui.dp(1), 0x66000000);
        handleIcon = LibIcons.make(c, LibIcons.DRAG, Ui.TEXT_SECONDARY, 24);
    }

    void applyPalette(Palette colors) {
        title.setColor(colors.text);
        titleS.setColor(colors.text);
        sub.setColor(colors.secondary);
        subS.setColor(colors.secondary);
        header.setColor(colors.secondary);
        np.setColor(colors == Palette.ONYX ? colors.surface : 0xFF1B1B1B);
    }

    private int rowHeight(int minimum, Paint primary, Paint secondary) {
        float lines = primary.getFontSpacing() + secondary.getFontSpacing() + lineGap;
        return Math.max(Ui.dpi(minimum), (int) Math.ceil(lines + Ui.dp(12)));
    }

    private TextPaint text(float sp, boolean bold, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(Ui.sp(ctx, sp));
        p.setColor(color);
        if (bold) p.setTypeface(android.os.Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 600, false) : Typeface.DEFAULT_BOLD);
        return p;
    }

    int heightOf(int type) {
        switch (type) {
            case TYPE_SMALL: return hSmall;
            case TYPE_TEXT: return hText;
            case TYPE_HEADER: return hHeader;
            default: return hNormal;
        }
    }

    float artSizeOf(int type) {
        return type == TYPE_SMALL ? artSmall : artNormal;
    }

    android.graphics.drawable.Drawable placeholder(int icon) {
        android.graphics.drawable.Drawable d = placeholders.get(icon);
        if (d == null) placeholders.put(icon, d = LibIcons.make(ctx, icon, 0xFF8A8A8A, 24));
        return d;
    }

    private final android.util.SparseArray<android.graphics.Bitmap> shadows = new android.util.SparseArray<>();
    /** Space around the art that its baked shadow needs, px. */
    final int shadowPad = (int) Math.ceil(Ui.dp(2) * 2 + Ui.dp(1)) + 1;

    /**
     * The art's dark base with its soft shadow, baked once per size and corner radius. Drawing a shadow layer for
     * every row on every frame is a blur on the GPU each time; a baked bitmap is one cheap textured quad.
     */
    android.graphics.Bitmap shadowFor(float size, float radius) {
        int key = Math.round(size) * 4096 + Math.round(radius * 8);
        android.graphics.Bitmap b = shadows.get(key);
        if (b != null) return b;
        int px = Math.round(size), side = px + 2 * shadowPad;
        b = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.drawRoundRect(shadowPad, shadowPad, shadowPad + px, shadowPad + px, radius, radius, shadow);
        b.prepareToDraw();
        shadows.put(key, b);
        return b;
    }

    /** Now-playing background strength (0..1) for a row id. */
    float npAlpha(Object id) {
        if (id == null) return 0;
        if (id.equals(npKey)) return npT;
        if (id.equals(npPrevKey)) return 1f - npT;
        return 0;
    }
}
