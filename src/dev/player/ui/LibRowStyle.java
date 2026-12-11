package dev.player.ui;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;

/** Shared sizes, paints and now-playing state for every row of one LibraryListView (spec 6.3). Built once per list. */
final class LibRowStyle {
    static final int TYPE_NORMAL = 0, TYPE_SMALL = 1, TYPE_TEXT = 2, TYPE_HEADER = 3, TYPE_COUNT = 4;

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

    // drag handle
    final float handleW = Ui.dp(48);
    final android.graphics.drawable.Drawable handleIcon;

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
        handleIcon = LibIcons.make(c, LibIcons.DRAG, Ui.TEXT_SECONDARY, 24);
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
