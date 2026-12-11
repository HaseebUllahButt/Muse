package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;

/**
 * Fast-scroll bar (spec 6.4), laid over a list at full size. Draws a thumb or a letter column on the right edge plus
 * the letter popup. Only claims touches that start on the bar, so the list below gets every other touch.
 */
public class FastScrollView extends View {
    /** Draggable thumb that maps to a 0..1 scroll fraction. */
    public static final int MODE_THUMB = 0;
    /** Column of "0", A-Z, "#" with a scroll-to-top icon above. */
    public static final int MODE_LETTERS = 1;

    /** Receives fast-scroll actions. */
    public interface Callback {
        /** Thumb dragged to a 0..1 fraction; scroll there and return the popup label (or null for none). */
        String onThumbDrag(float fraction);
        /** Letter section touched: 0 = "0", 1..26 = A..Z, 27 = "#". */
        void onLetter(int section);
        /** Scroll-to-top icon tapped. */
        void onScrollTop();
    }

    private static final long FADE_MS = 250, PRESS_MS = 250, POPUP_MS = 250, HIDE_DELAY_MS = 1500;
    private static final float WIDEN = 1.5f;
    private static final int SLOTS = LibSections.COUNT + 1; // icon + letters

    private final float clearTop = Ui.dp(110), clearBottom = Ui.dp(110), padLeft = Ui.dp(14);
    private final float thumbW = Ui.dp(10), thumbH = Ui.dp(64), thumbR = Ui.dp(5), thumbRPressed = Ui.dp(10);
    /** [proposed] Letter column width; the spec gives only the 14 dp padding and the 10 dp thumb. */
    private final float colW = Ui.dp(20), colR = Ui.dp(4);
    /** [proposed] Gap between the bar and the screen's right edge. */
    private final float rightInset = 0;
    private final float popupSize = Ui.dp(100), popupR = Ui.dp(20), popupGap = Ui.dp(8);

    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint colPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint letterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Icons.IconDrawable topIcon;
    private final RectF rect = new RectF();

    private final NavAnim show, press, popup;
    private final int slop;

    private Callback callback;
    private int mode = MODE_THUMB;
    private boolean scrollable;
    private float fraction;
    private boolean down, dragging;
    private float downY, grabOffset, thumbTop;
    private int letter = -1;
    private String popupLabel;
    private float letterCenterOffset;

    private final Runnable hide = () -> { if (!down) show().to(0); };

    public FastScrollView(Context c) {
        super(c);
        Runnable inv = this::invalidate;
        show = new NavAnim(0, FADE_MS, new LinearInterpolator(), inv);
        press = new NavAnim(0, PRESS_MS, Ease.DECEL1, inv);
        popup = new NavAnim(0, POPUP_MS, Ease.DECEL1, inv);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        colPaint.setColor(0xAA111111);
        letterPaint.setTextAlign(Paint.Align.CENTER);
        letterPaint.setTypeface(Typeface.DEFAULT_BOLD);
        popupPaint.setColor(0xAA555555);
        popupText.setColor(Ui.TEXT_PRIMARY);
        popupText.setTextAlign(Paint.Align.CENTER);
        popupText.setTextSize(Ui.dp(80));
        topIcon = Icons.make(c, Icons.SCROLL_TOP, Ui.TEXT_SECONDARY, 16);
    }

    private NavAnim show() { return show; }

    /** Sets the action callback. */
    public void setCallback(Callback cb) { callback = cb; }

    /** Picks MODE_THUMB or MODE_LETTERS. */
    public void setMode(int m) { if (m != mode) { mode = m; invalidate(); } }

    /** Returns the current mode. */
    public int getMode() { return mode; }

    /** Turns the bar on or off (off for lists too short to need it). */
    public void setScrollable(boolean s) {
        if (s == scrollable) return;
        scrollable = s;
        if (!s) { removeCallbacks(hide); show.snap(0); }
    }

    /** Moves the thumb to the list's 0..1 scroll fraction (ignored while the user drags the bar). */
    public void setScrollFraction(float f) {
        f = Ease.clamp(f, 0, 1);
        if (dragging || f == fraction) return;
        fraction = f;
        if (show.value > 0) invalidate();
    }

    /** Shows the bar and restarts the 1500 ms auto-hide. */
    public void awake() {
        if (!scrollable) return;
        show.to(1);
        removeCallbacks(hide);
        if (!down) postDelayed(hide, HIDE_DELAY_MS);
    }

    /** True while the user holds the bar. */
    public boolean isDragging() { return down; }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float colH = Math.max(0, h - clearTop - clearBottom);
        letterPaint.setTextSize(Math.max(1, colH / LibSections.COUNT * 0.45f));
        Paint.FontMetrics fm = letterPaint.getFontMetrics();
        letterCenterOffset = -(fm.ascent + fm.descent) / 2f;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(hide);
    }

    private float trackTop() { return clearTop; }
    private float trackBottom() { return Math.max(clearTop + thumbH, getHeight() - clearBottom); }
    private float widen() { return Ease.lerp(1f, WIDEN, press.value); }
    private float barWidth() { return (mode == MODE_LETTERS ? colW : thumbW) * widen(); }
    private float barRight() { return getWidth() - rightInset; }

    private float thumbTopFor(float f) {
        return trackTop() + f * (trackBottom() - trackTop() - thumbH);
    }

    @Override protected void onDraw(Canvas c) {
        float vis = show.value;
        if (vis <= 0.001f || !scrollable) return;
        float right = barRight(), left = right - barWidth();
        if (mode == MODE_LETTERS) drawLetters(c, left, right, vis);
        else drawThumb(c, left, right, vis);
        float pv = popup.value * vis;
        if (pv > 0.001f && popupLabel != null) drawPopup(c, left, pv);
    }

    private void drawThumb(Canvas c, float left, float right, float vis) {
        float top = dragging ? thumbTop : thumbTopFor(fraction);
        int g = Math.round(Ease.lerp(0x88, 0x44, press.value));
        thumbPaint.setColor(0xFF000000 | (g << 16) | (g << 8) | g);
        thumbPaint.setAlpha(Math.round(255 * vis));
        float r = Math.min(Ease.lerp(thumbR, thumbRPressed, press.value), (right - left) / 2f);
        rect.set(left, top, right, top + thumbH);
        c.drawRoundRect(rect, r, r, thumbPaint);
    }

    private void drawLetters(Canvas c, float left, float right, float vis) {
        float top = trackTop(), bottom = trackBottom();
        colPaint.setAlpha(Math.round(0xAA * vis));
        rect.set(left, top, right, bottom);
        c.drawRoundRect(rect, colR, colR, colPaint);
        int col = lerpColor(Ui.TEXT_SECONDARY, Ui.TEXT_PRIMARY, press.value);
        letterPaint.setColor(col);
        letterPaint.setAlpha(Math.round(255 * vis));
        float slotH = (bottom - top) / SLOTS, cx = (left + right) / 2f;
        int is = Math.round(Math.min(slotH, right - left) * 0.8f);
        topIcon.setColor(col);
        topIcon.setAlpha(Math.round(255 * vis));
        int icx = Math.round(cx), icy = Math.round(top + slotH / 2f);
        topIcon.setBounds(icx - is / 2, icy - is / 2, icx - is / 2 + is, icy - is / 2 + is);
        topIcon.draw(c);
        for (int i = 0; i < LibSections.COUNT; i++) {
            float cy = top + slotH * (i + 1.5f);
            c.drawText(LibSections.LABELS[i], cx, cy + letterCenterOffset, letterPaint);
        }
    }

    private void drawPopup(Canvas c, float barLeft, float alpha) {
        float cy;
        if (mode == MODE_LETTERS) {
            float slotH = (trackBottom() - trackTop()) / SLOTS;
            cy = trackTop() + slotH * (Math.max(0, letter) + 1.5f);
        } else {
            cy = (dragging ? thumbTop : thumbTopFor(fraction)) + thumbH / 2f;
        }
        float half = popupSize / 2f;
        cy = Ease.clamp(cy, half, Math.max(half, getHeight() - half));
        float r = barLeft - popupGap, l = r - popupSize, cx = (l + r) / 2f;
        float s = Ease.lerp(0.9f, 1f, popup.value);
        int save = c.save();
        c.scale(s, s, cx, cy);
        popupPaint.setAlpha(Math.round(0xAA * alpha));
        rect.set(l, cy - half, r, cy + half);
        c.drawRoundRect(rect, popupR, popupR, popupPaint);
        popupText.setAlpha(Math.round(255 * alpha));
        float off = -(popupText.ascent() + popupText.descent()) / 2f;
        c.drawText(popupLabel, cx, cy + off, popupText);
        c.restoreToCount(save);
    }

    private static int lerpColor(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | (Math.round(ar + (br - ar) * t) << 16) | (Math.round(ag + (bg - ag) * t) << 8)
                | Math.round(ab + (bb - ab) * t);
    }

    private boolean hit(float x, float y) {
        if (!scrollable || show.value <= 0.05f) return false;
        float right = barRight();
        if (x < right - barWidth() - padLeft || x > getWidth()) return false;
        if (mode == MODE_LETTERS) return y >= trackTop() && y <= trackBottom();
        // the whole track is grabbable; a touch off the thumb jumps it to the finger once the drag starts
        return y >= trackTop() - padLeft && y <= trackBottom() + padLeft;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (!hit(e.getX(), y)) return false;
                down = true;
                dragging = false;
                downY = y;
                float t = thumbTopFor(fraction);
                thumbTop = t;
                grabOffset = (y >= t && y <= t + thumbH) ? y - t : thumbH / 2f;
                letter = -1;
                removeCallbacks(hide);
                show.to(1);
                press.to(1);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (!down) return false;
                if (!dragging && Math.abs(y - downY) > slop) dragging = true;
                if (dragging) track(y);
                return true;
            case MotionEvent.ACTION_UP:
                if (!down) return false;
                if (!dragging) tap(y);
                end();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (!down) return false;
                end();
                return true;
            default:
                return down;
        }
    }

    private void track(float y) {
        if (mode == MODE_LETTERS) {
            int slot = LibSections.slotAt(y, trackTop(), trackBottom(), SLOTS);
            if (slot == 0) {
                if (letter != -2) { letter = -2; popup.to(0); if (callback != null) callback.onScrollTop(); }
                return;
            }
            int l = slot - 1;
            if (l != letter) {
                letter = l;
                popupLabel = LibSections.LABELS[l];
                popup.to(1);
                if (callback != null) callback.onLetter(l);
                invalidate();
            }
        } else {
            float top = Ease.clamp(y - grabOffset, trackTop(), trackBottom() - thumbH);
            thumbTop = top;
            float range = trackBottom() - trackTop() - thumbH;
            fraction = range > 0 ? (top - trackTop()) / range : 0;
            String label = callback != null ? callback.onThumbDrag(fraction) : null;
            popupLabel = label;
            popup.to(label != null ? 1 : 0);
            invalidate();
        }
    }

    private void tap(float y) {
        if (mode == MODE_LETTERS) {
            int slot = LibSections.slotAt(y, trackTop(), trackBottom(), SLOTS);
            if (callback == null) return;
            if (slot == 0) callback.onScrollTop();
            else callback.onLetter(slot - 1);
        }
    }

    private void end() {
        down = false;
        dragging = false;
        press.to(0);
        popup.to(0);
        removeCallbacks(hide);
        postDelayed(hide, HIDE_DELAY_MS);
        invalidate();
    }
}
