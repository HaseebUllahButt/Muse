package dev.player.ui;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.AnimationUtils;

/**
 * One custom-drawn library row (normal, small, text-only or section header). Text is
 * ellipsised on bind, not in onDraw, so long titles never overlap.
 */
final class LibRowView extends android.widget.FrameLayout {
    private android.widget.ImageButton lyrics;
    private static final long ART_FADE_MS = 200;
    private static final String[] NUMS = new String[1000];
    private static final int[] EMPTY_STATE = new int[0];

    final LibRowStyle s;
    final int type;
    LibraryListView.Row row;
    private Object npId;

    private final LibArtPainter art = new LibArtPainter();
    private final RectF artRect = new RectF(), rect = new RectF();
    private long artFadeStart;
    private boolean textDirty = true;

    private String tTitle, tSub, tMeta, tNum;
    private float textX, numX, titleY, subY, metaY, metaX, numY;
    private boolean metaRight;

    LibRowView(android.content.Context c, LibRowStyle style, int type) {
        super(c);
        setWillNotDraw(false);
        s = style;
        this.type = type;
        if (type != LibRowStyle.TYPE_HEADER) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(0xFFFFFFFF);
            mask.setCornerRadius(s.npRadius);
            InsetDrawable inset = new InsetDrawable(mask, Math.round(s.npLeft), Math.round(s.npTopBottom),
                    Math.round(s.npRight), Math.round(s.npTopBottom));
            setForeground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, inset));
        }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(s.heightOf(type), MeasureSpec.EXACTLY));
    }

    /** Binds row data; cached is the art bitmap if already in memory. */
    void bind(LibraryListView.Row r, Bitmap cached) {
        row = r;
        if (r.lyrics != null && lyrics == null) {
            lyrics = new android.widget.ImageButton(getContext());
            lyrics.setImageResource(dev.player.R.drawable.muse_lyrics);
            lyrics.setColorFilter(Ui.TEXT_SECONDARY);
            lyrics.setBackgroundResource(android.R.drawable.list_selector_background);
            lyrics.setFocusable(false);
            lyrics.setOnClickListener(v -> { if (row.lyrics != null) row.lyrics.run(); });
            LayoutParams lp = new LayoutParams(Ui.dpi(48), Ui.dpi(48),
                    android.view.Gravity.RIGHT | android.view.Gravity.CENTER_VERTICAL);
            lp.rightMargin = Ui.dpi(8);
            addView(lyrics, lp);
        }
        if (lyrics != null) {
            lyrics.setVisibility(r.lyrics == null ? GONE : VISIBLE);
            lyrics.setContentDescription("Lyrics for " + r.title);
        }
        npId = r.id != null ? r.id : r.artKey;
        art.setBitmap(cached);
        artFadeStart = 0;
        textDirty = true;
        if (getWidth() > 0) layoutText();
        invalidate();
    }

    /** Sets art that arrived later for the row with this key; fades in over 200 ms. */
    void offerArt(Object key, Bitmap b) {
        if (row == null || !key.equals(row.artKey)) return;
        if (!art.setBitmap(b)) return;
        artFadeStart = b != null ? AnimationUtils.currentAnimationTimeMillis() : 0;
        invalidate();
    }

    /** Where the art sits in this view (empty for text-only and header rows). */
    void getArtRect(RectF out) {
        if (textDirty && row != null && getWidth() > 0) layoutText();
        if (type == LibRowStyle.TYPE_NORMAL || type == LibRowStyle.TYPE_SMALL) out.set(artRect); else out.setEmpty();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        textDirty = true;
        if (row != null) layoutText();
    }

    // ---------------- layout ----------------

    private static String ell(String t, TextPaint p, float avail) {
        if (t == null || t.isEmpty() || avail <= 0) return null;
        return TextUtils.ellipsize(t, p, avail, TextUtils.TruncateAt.END).toString();
    }

    private static String num(int n) {
        if (n <= 0) return null;
        if (n >= NUMS.length) return Integer.toString(n);
        String v = NUMS[n];
        if (v == null) NUMS[n] = v = Integer.toString(n);
        return v;
    }

    private static float lineH(Paint p) { return p.descent() - p.ascent(); }

    private void layoutText() {
        textDirty = false;
        LibraryListView.Row r = row;
        int w = getWidth(), h = getHeight();
        if (r == null || w == 0) return;
        if (type == LibRowStyle.TYPE_HEADER) {
            textX = s.textOnlyLeft;
            tTitle = ell(r.title, s.header, w - textX - s.textRight);
            titleY = h / 2f - (s.header.ascent() + s.header.descent()) / 2f;
            return;
        }
        float left;
        if (type == LibRowStyle.TYPE_NORMAL) {
            float top = (h - s.artNormal) / 2f;
            artRect.set(s.artLeftNormal, top, s.artLeftNormal + s.artNormal, top + s.artNormal);
            left = artRect.right + s.artGapNormal;
        } else if (type == LibRowStyle.TYPE_SMALL) {
            float top = (h - s.artSmall) / 2f;
            artRect.set(s.artLeftSmall, top, s.artLeftSmall + s.artSmall, top + s.artSmall);
            left = artRect.right + s.artGapSmall;
        } else {
            left = s.textOnlyLeft;
        }
        tNum = num(r.trackNo);
        if (tNum != null) {
            numX = left + s.numW / 2f;
            numY = h / 2f - (s.num.ascent() + s.num.descent()) / 2f;
            left += s.numW;
        }
        textX = left;
        float right = w - (r.lyrics != null ? Ui.dp(60) : r.handle ? s.handleW : s.textRight);

        if (type == LibRowStyle.TYPE_NORMAL) {
            metaRight = false;
            float avail = right - left;
            tTitle = ell(r.title, s.title, avail);
            tSub = ell(r.subtitle, s.sub, avail);
            if (r.artShape == LibraryListView.Row.TRACK && r.title != null && !r.title.equals(tTitle)) {
                int split = r.title.indexOf(" | ");
                if (split > 0) {
                    tTitle = ell(r.title.substring(0, split), s.title, avail);
                    tSub = ell(r.title.substring(split + 1), s.sub, avail);
                }
            }
            tMeta = ell(r.meta, s.meta, avail);
            // stack the present lines and centre the block in the row
            float block = 0;
            if (tTitle != null) block += lineH(s.title);
            if (tSub != null) block += lineH(s.sub);
            if (tMeta != null) block += s.metaTop + lineH(s.meta);
            float y = (h - block) / 2f;
            if (tTitle != null) { titleY = y - s.title.ascent(); y += lineH(s.title); }
            if (tSub != null) { subY = y - s.sub.ascent(); y += lineH(s.sub); }
            if (tMeta != null) { y += s.metaTop; metaY = y - s.meta.ascent(); }
            return;
        }

        // small and text-only rows: meta sits on the right, 28 dp from the edge
        metaRight = true;
        TextPaint tp = type == LibRowStyle.TYPE_SMALL ? s.titleS : s.title;
        TextPaint sp = type == LibRowStyle.TYPE_SMALL ? s.subS : s.sub;
        float metaEdge = r.handle ? w - s.handleW : w - s.metaRightSmall;
        tMeta = ell(r.meta, s.metaS, (metaEdge - left) * 0.4f);
        float metaW = tMeta != null ? s.metaS.measureText(tMeta) + Ui.dp(12) : 0;
        metaX = metaEdge - (tMeta != null ? s.metaS.measureText(tMeta) : 0);
        metaY = h / 2f - (s.metaS.ascent() + s.metaS.descent()) / 2f;
        float avail = Math.min(right, metaEdge - metaW) - left;
        tTitle = ell(r.title, tp, avail);
        tSub = ell(r.subtitle, sp, avail);
        float mid = h / 2f;
        if (type == LibRowStyle.TYPE_SMALL) {
            // title ends at the middle line, second line starts at it
            if (tSub != null) { titleY = mid - tp.descent(); subY = mid - sp.ascent(); }
            else titleY = mid - (tp.ascent() + tp.descent()) / 2f;
        } else {
            float block = (tTitle != null ? lineH(tp) : 0) + (tSub != null ? lineH(sp) : 0);
            float y = (h - block) / 2f;
            if (tTitle != null) { titleY = y - tp.ascent(); y += lineH(tp); }
            if (tSub != null) subY = y - sp.ascent();
        }
    }

    // ---------------- drawing ----------------

    @Override protected void onDraw(Canvas c) {
        if (row == null) return;
        if (textDirty) layoutText();
        int w = getWidth(), h = getHeight();
        if (type == LibRowStyle.TYPE_HEADER) {
            if (tTitle != null) c.drawText(tTitle, textX, titleY, s.header);
            return;
        }
        if (row.ghost) return; // the dragged row floats above; leave its slot empty
        float npa = s.npAlpha(npId);
        if (npa > 0.002f) {
            rect.set(s.npLeft, s.npTopBottom, w - s.npRight, h - s.npTopBottom);
            float rr = Math.min(s.npRadius, rect.height() / 2f);
            s.np.setAlpha(Math.round(255 * npa));
            c.drawRoundRect(rect, rr, rr, s.np);
        }
        if (type != LibRowStyle.TYPE_TEXT) drawArt(c);
        if (tNum != null) c.drawText(tNum, numX, numY, s.num);
        boolean small = type == LibRowStyle.TYPE_SMALL;
        if (tTitle != null) c.drawText(tTitle, textX, titleY, small ? s.titleS : s.title);
        if (tSub != null) c.drawText(tSub, textX, subY, small ? s.subS : s.sub);
        if (tMeta != null) {
            if (metaRight) c.drawText(tMeta, metaX, metaY, s.metaS);
            else c.drawText(tMeta, textX, metaY, s.meta);
        }
        if (row.handle) {
            Drawable d = s.handleIcon;
            int is = Math.round(Ui.dp(24));
            int l = Math.round(w - s.handleW / 2f - is / 2f - Ui.dp(4)), t = Math.round(h / 2f - is / 2f);
            d.setBounds(l, t, l + is, t + is);
            d.draw(c);
        }
    }

    private void drawArt(Canvas c) {
        float size = artRect.width();
        float r;
        int shape = row.artShape;
        if (shape == LibraryListView.Row.CIRCLE) r = size / 2f;
        else if (type == LibRowStyle.TYPE_SMALL) r = s.rSmall;
        else r = shape == LibraryListView.Row.ALBUM ? s.rAlbum : s.rTrack;
        int alpha = 255;
        if (artFadeStart != 0) {
            long dt = AnimationUtils.currentAnimationTimeMillis() - artFadeStart;
            if (dt >= ART_FADE_MS) artFadeStart = 0;
            else { alpha = (int) (255 * dt / ART_FADE_MS); postInvalidateOnAnimation(); }
        }
        paintArt(c, art, r, row, alpha, type == LibRowStyle.TYPE_SMALL ? 0.62f : 0.4f);
    }

    /** Shadow, placeholder (icon on dark) and the bitmap cross-faded in, inside artRect. */
    private void paintArt(Canvas c, LibArtPainter painter, float r, LibraryListView.Row data, int alpha, float iconFrac) {
        float size = artRect.width();
        c.drawBitmap(s.shadowFor(size, r), artRect.left - s.shadowPad, artRect.top - s.shadowPad, null);
        boolean has = painter.has();
        if (!has || alpha < 255) {
            c.drawRoundRect(artRect, r, r, s.noArt);
            int shape = data.artShape;
            int icon = data.icon >= 0 ? data.icon
                    : shape == LibraryListView.Row.CIRCLE ? Icons.ARTIST
                    : shape == LibraryListView.Row.ALBUM ? Icons.ALBUM : Icons.SONG;
            Drawable d = s.placeholder(icon);
            int is = Math.round(Math.min(size * iconFrac, Ui.dp(64)));
            int l = Math.round(artRect.centerX() - is / 2f), t = Math.round(artRect.centerY() - is / 2f);
            d.setBounds(l, t, l + is, t + is);
            d.setAlpha(255 - (has ? alpha : 0));
            d.draw(c);
        }
        if (has) painter.draw(c, artRect, r, alpha);
    }
}
