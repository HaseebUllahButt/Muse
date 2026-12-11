package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** Big category title at the top of a library list; it is a list header so it scrolls with the rows. */
final class LibHeaderView extends View {
    // [proposed] sizes: the spec gives no numbers for the list title
    private final float left = Ui.dp(20), right = Ui.dp(28), padTop = Ui.dp(20), padBottom = Ui.dp(16), gap = Ui.dp(2);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private CharSequence rawTitle, rawSub;
    private String tTitle, tSub;

    LibHeaderView(Context c) {
        super(c);
        title.setTextSize(Ui.dp(30));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setColor(Ui.TEXT_PRIMARY);
        sub.setTextSize(Ui.dp(13));
        sub.setColor(Ui.TEXT_SECONDARY);
    }

    void set(CharSequence t, CharSequence s) {
        boolean relayout = (rawSub == null || rawSub.length() == 0) != (s == null || s.length() == 0);
        rawTitle = t;
        rawSub = s;
        ellipsize();
        if (relayout) requestLayout();
        invalidate();
    }

    private boolean hasSub() { return rawSub != null && rawSub.length() > 0; }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        float h = padTop + (title.descent() - title.ascent()) + padBottom;
        if (hasSub()) h += gap + (sub.descent() - sub.ascent());
        setMeasuredDimension(getDefaultSize(0, wSpec), Math.round(h));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { ellipsize(); }

    private void ellipsize() {
        float avail = getWidth() - left - right;
        tTitle = avail > 0 && rawTitle != null ? TextUtils.ellipsize(rawTitle, title, avail, TextUtils.TruncateAt.END).toString() : null;
        tSub = avail > 0 && hasSub() ? TextUtils.ellipsize(rawSub, sub, avail, TextUtils.TruncateAt.END).toString() : null;
    }

    @Override protected void onDraw(Canvas c) {
        float y = padTop - title.ascent();
        if (tTitle != null) c.drawText(tTitle, left, y, title);
        if (tSub != null) c.drawText(tSub, left, y + title.descent() + gap - sub.ascent(), sub);
    }
}
