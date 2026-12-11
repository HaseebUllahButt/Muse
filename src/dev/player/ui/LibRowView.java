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
 * One custom-drawn library row (normal, small, text-only, section header, or a row of two grid cells). Text is
 * ellipsised on bind, not in onDraw, so long titles never overlap.
 */
final class LibRowView extends View {
    private static final long ART_FADE_MS = 200;
    private static final String[] NUMS = new String[1000];
    private static final int[] EMPTY_STATE = new int[0];

    final LibRowStyle s;
    final int type;
    LibraryListView.Row row;
    /** Grid rows: the cells (second may be null). */
    final LibraryListView.Row[] cells = new LibraryListView.Row[2];
    private Object npId;

    private final LibArtPainter art = new LibArtPainter();
    private final LibArtPainter[] cellArt = {new LibArtPainter(), new LibArtPainter()};
    private final long[] cellFade = new long[2];
    private final RectF artRect = new RectF(), rect = new RectF();
    private long artFadeStart;
    private boolean textDirty = true;

    private String tTitle, tSub, tMeta, tNum;
    private final String[] gTitle = new String[2], gSub = new String[2];
    private float textX, numX, titleY, subY, metaY, metaX, numY;
    private boolean metaRight;

    private RippleDrawable[] cellRipple;
    private int activeCell;

    LibRowView(android.content.Context c, LibRowStyle style, int type) {
        super(c);
        s = style;
        this.type = type;
        if (type == LibRowStyle.TYPE_GRID) {
            cellRipple = new RippleDrawable[2];
            for (int i = 0; i < 2; i++) {
                GradientDrawable mask = new GradientDrawable();
                mask.setColor(0xFFFFFFFF);
                mask.setCornerRadius(s.gridR);
                cellRipple[i] = new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, mask);
                cellRipple[i].setCallback(this);
            }
        } else if (type != LibRowStyle.TYPE_HEADER) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(0xFFFFFFFF);
            mask.setCornerRadius(s.npRadius);
            InsetDrawable inset = new InsetDrawable(mask, Math.round(s.npLeft), Math.round(s.npTopBottom),
                    Math.round(s.npRight), Math.round(s.npTopBottom));
            setForeground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, inset));
        }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), wSpec), s.heightOf(type));
    }

    /** Binds row data; cached is the art bitmap if already in memory. */
    void bind(LibraryListView.Row r, Bitmap cached) {
        row = r;
        cells[0] = cells[1] = null;
        npId = r.id != null ? r.id : r.artKey;
        art.setBitmap(cached);
        artFadeStart = 0;
        textDirty = true;
        if (getWidth() > 0) layoutText();
        invalidate();
    }

    /** Binds a grid row of one or two cells. */
    void bindGrid(LibraryListView.Row a, LibraryListView.Row b, Bitmap ca, Bitmap cb) {
        row = a;
        cells[0] = a;
        cells[1] = b;
        cellArt[0].setBitmap(ca);
        cellArt[1].setBitmap(cb);
        cellFade[0] = cellFade[1] = 0;
        textDirty = true;
        if (getWidth() > 0) layoutText();
        invalidate();
    }

    /** Sets art that arrived later for the row or cell with this key; fades in over 200 ms. */
    void offerArt(Object key, Bitmap b) {
        if (type == LibRowStyle.TYPE_GRID) {
            for (int i = 0; i < 2; i++) {
                if (cells[i] != null && key.equals(cells[i].artKey) && cellArt[i].setBitmap(b)) {
                    cellFade[i] = b != null ? AnimationUtils.currentAnimationTimeMillis() : 0;
                    invalidate();
                }
            }
            return;
        }
        if (row == null || !key.equals(row.artKey)) return;
        if (!art.setBitmap(b)) return;
        artFadeStart = b != null ? AnimationUtils.currentAnimationTimeMillis() : 0;
        invalidate();
    }

    /** Cell under x for grid rows (0 or 1). */
    int cellAt(float x) { return x < getWidth() / 2f ? 0 : 1; }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        textDirty = true;
        if (row != null) layoutText();
    }

    // ---------------- grid ripples ----------------

    @Override public void drawableHotspotChanged(float x, float y) {
        super.drawableHotspotChanged(x, y);
        if (cellRipple == null) return;
        int c = cellAt(x);
        if (c != activeCell) { cellRipple[activeCell].setState(EMPTY_STATE); activeCell = c; }
        cellRipple[c].setHotspot(x, y);
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        if (cellRipple == null) return;
        boolean ok = cells[activeCell] != null;
        cellRipple[activeCell].setState(ok ? getDrawableState() : EMPTY_STATE);
    }

    @Override protected boolean verifyDrawable(Drawable who) {
        if (cellRipple != null && (who == cellRipple[0] || who == cellRipple[1])) return true;
        return super.verifyDrawable(who);
    }

    @Override public void jumpDrawablesToCurrentState() {
        super.jumpDrawablesToCurrentState();
        if (cellRipple != null) for (RippleDrawable d : cellRipple) d.jumpToCurrentState();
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

    private float cellLeft(int i) { return s.gridPad + i * (s.gridArt() + s.gridGap); }

    private void layoutText() {
        textDirty = false;
        LibraryListView.Row r = row;
        int w = getWidth(), h = getHeight();
        if (r == null || w == 0) return;
        if (type == LibRowStyle.TYPE_GRID) {
            float a = s.gridArt();
            for (int i = 0; i < 2; i++) {
                LibraryListView.Row c = cells[i];
                gTitle[i] = c == null ? null : ell(c.title, s.titleG, a);
                gSub[i] = c == null ? null : ell(c.subtitle, s.subG, a);
                if (cellRipple != null) {
                    float l = cellLeft(i);
                    cellRipple[i].setBounds(Math.round(l - Ui.dp(6)), 0, Math.round(l + a + Ui.dp(6)), h);
                }
            }
            titleY = s.gridTop + a + s.gridTextTop - s.titleG.ascent();
            subY = titleY + s.titleG.descent() - s.subG.ascent();
            return;
        }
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
        float right = w - (r.handle ? s.handleW : s.textRight);

        if (type == LibRowStyle.TYPE_NORMAL) {
            metaRight = false;
            float avail = right - left;
            tTitle = ell(r.title, s.title, avail);
            tSub = ell(r.subtitle, s.sub, avail);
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
        if (type == LibRowStyle.TYPE_GRID) { drawGrid(c); return; }
        int w = getWidth(), h = getHeight();
        if (type == LibRowStyle.TYPE_HEADER) {
            if (tTitle != null) c.drawText(tTitle, textX, titleY, s.header);
            return;
        }
        if (row.ghost) return; // the dragged row floats above; leave its slot empty
        float npa = s.npAlpha(npId);
        boolean checked = s.selecting && row.checked;
        if (npa > 0.002f || checked) {
            rect.set(s.npLeft, s.npTopBottom, w - s.npRight, h - s.npTopBottom);
            float rr = Math.min(s.npRadius, rect.height() / 2f);
            if (checked) c.drawRoundRect(rect, rr, rr, s.checkedBg);
            else {
                s.np.setAlpha(Math.round(255 * npa));
                c.drawRoundRect(rect, rr, rr, s.np);
            }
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
        if (s.selecting) {
            if (type == LibRowStyle.TYPE_TEXT) drawBadge(c, w - s.metaRightSmall - Ui.dp(4), h / 2f, Ui.dp(11), row.checked);
            else {
                float br = type == LibRowStyle.TYPE_SMALL ? Ui.dp(8) : Ui.dp(11);
                drawBadge(c, artRect.right - br * 0.6f, artRect.bottom - br * 0.6f, br, row.checked);
            }
        }
    }

    private void drawBadge(Canvas c, float cx, float cy, float r, boolean on) {
        if (on) {
            c.drawCircle(cx, cy, r, s.badgeFill);
            int is = Math.round(r * 1.4f);
            s.checkIcon.setBounds(Math.round(cx - is / 2f), Math.round(cy - is / 2f), Math.round(cx + is / 2f), Math.round(cy + is / 2f));
            s.checkIcon.draw(c);
        } else {
            s.noArt.setAlpha(200);
            c.drawCircle(cx, cy, r, s.noArt);
            s.noArt.setAlpha(255);
            c.drawCircle(cx, cy, r - Ui.dp(1), s.badgeRing);
        }
    }

    private void drawGrid(Canvas c) {
        float a = s.gridArt();
        for (int i = 0; i < 2; i++) {
            LibraryListView.Row cell = cells[i];
            if (cell == null) continue;
            float l = cellLeft(i);
            artRect.set(l, s.gridTop, l + a, s.gridTop + a);
            boolean checked = s.selecting && cell.checked;
            if (checked) {
                rect.set(l - Ui.dp(6), 0, l + a + Ui.dp(6), getHeight());
                c.drawRoundRect(rect, s.gridR + Ui.dp(4), s.gridR + Ui.dp(4), s.checkedBg);
            }
            int alpha = 255;
            if (cellFade[i] != 0) {
                long dt = AnimationUtils.currentAnimationTimeMillis() - cellFade[i];
                if (dt >= ART_FADE_MS) cellFade[i] = 0;
                else { alpha = (int) (255 * dt / ART_FADE_MS); postInvalidateOnAnimation(); }
            }
            paintArt(c, cellArt[i], s.gridR, cell, alpha, 0.3f);
            Object id = cell.id != null ? cell.id : cell.artKey;
            float npa = s.npAlpha(id);
            if (npa > 0.002f) {
                // now playing: a small white dot under the art's corner
                s.badgeFill.setAlpha(Math.round(255 * npa));
                c.drawCircle(artRect.right - Ui.dp(14), artRect.bottom - Ui.dp(14), Ui.dp(5), s.badgeFill);
                s.badgeFill.setAlpha(255);
            }
            if (gTitle[i] != null) c.drawText(gTitle[i], l, titleY, s.titleG);
            if (gSub[i] != null) c.drawText(gSub[i], l, subY, s.subG);
            if (s.selecting) drawBadge(c, artRect.right - Ui.dp(18), artRect.top + Ui.dp(18), Ui.dp(12), cell.checked);
            if (cellRipple != null) cellRipple[i].draw(c);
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
        c.drawRoundRect(artRect, r, r, s.shadow);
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
