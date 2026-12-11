package dev.player.lyrics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import dev.player.ui.Ease;
import dev.player.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Draws lyrics. Synced: the current line is big, white and bold; others are dimmed and a bit
 * smaller; the list glides so the current line sits about 40% from the top; word timing fills
 * word by word. Tap a line to seek. A manual scroll pauses auto-scroll for 3 s.
 * Plain: simple scrollable text. Pinch changes the text size.
 */
final class LyricsView extends View {

    /** Where the time comes from. */
    interface Clock {
        int position();
        boolean playing();
    }

    interface Listener {
        void onSeek(int ms);
        void onTextScale(float scale);
    }

    static final float MIN_SCALE = 0.7f, MAX_SCALE = 1.6f;
    private static final float ANCHOR = 0.4f;
    private static final float DIM_SCALE = 0.9f;
    private static final float DIM_ALPHA = 0.34f, USER_ALPHA = 0.62f, PLAIN_ALPHA = 0.9f;
    private static final long USER_HOLD_MS = 3000;
    private static final long LINE_MS = 620, JUMP_MS = 480, GLIDE_MS = 900, STAGGER_MS = 42;
    private static final int LEAD_MS = 80;
    /** Add a "..." line before the first line when the intro is at least this long. */
    private static final int INTRO_MIN_MS = 3000;

    private final Clock clock;
    private final Listener listener;
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final TextPaint footPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector pinch;
    private final float syncedSp, plainSp;

    /** A laid-out line. */
    private static final class Row {
        LyricsDoc.Line line;
        int time, end;
        boolean gap;
        StaticLayout layout;
        float top, height;
        float emph;          // 0 dim .. 1 current (animated)
        boolean rtl;
    }

    private LyricsDoc doc;
    private final List<Row> rows = new ArrayList<>();
    private String footer;
    private StaticLayout footLayout;
    private float footTop, contentHeight;
    private int laidWidth = -1;
    private float textScale = 1f;

    private float scroll;          // content y shown at paddingTop
    private int cur = -1;
    // Auto-scroll animation.
    private float animFrom, animTo;
    private long animStart = -1, animDur;
    private boolean animStagger;
    private int animIdx;
    // Manual scrolling.
    private boolean user, touching, scaling;
    private long userUntil;
    private float userBlend;
    // Smoothed position.
    private int lastRp = -1;
    private long lastRpAt;
    private int seekMs = -1;
    private long seekUntil;
    private long lastFrame;
    private int flashIdx = -1;
    private long flashAt;

    private final Runnable poll = this::invalidate;

    LyricsView(Context c, Clock clock, Listener listener) {
        super(c);
        this.clock = clock;
        this.listener = listener;
        syncedSp = Ui.sp(c, 25);
        plainSp = Ui.sp(c, 19);
        paint.setColor(0xFFFFFFFF);
        footPaint.setColor(Ui.TEXT_META);
        footPaint.setTextSize(Ui.sp(c, 13));
        dotPaint.setColor(0xFFFFFFFF);
        scroller = new OverScroller(c, Ease.DECEL2::getInterpolation);
        setVerticalFadingEdgeEnabled(true);
        setFadingEdgeLength(Ui.dpi(56));
        setClickable(true);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                if (!scroller.isFinished()) scroller.forceFinished(true);
                return true;
            }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (scaling || e2.getPointerCount() > 1) return false;
                startUser();
                scroll = clampScroll(scroll + dy);
                invalidate();
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (scaling) return false;
                startUser();
                scroller.fling(0, Math.round(scroll), 0, Math.round(-vy), 0, 0,
                        Math.round(minScroll()), Math.round(maxScroll()), 0, Ui.dpi(40));
                invalidate();
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                tap(e.getY());
                return true;
            }
        });
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                scaling = true;
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector d) {
                setTextScale(textScale * d.getScaleFactor(), false);
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector d) {
                listener.onTextScale(textScale);
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    // ---------------------------------------------------------------- data

    /** Shows doc (null clears). footer is a small source note under the last line. */
    void setDoc(LyricsDoc doc, String footer) {
        this.doc = doc;
        this.footer = footer;
        rows.clear();
        cur = -1;
        user = false;
        userBlend = 0;
        animStart = -1;
        seekMs = -1;
        scroller.forceFinished(true);
        if (doc != null) {
            List<LyricsDoc.Line> ls = doc.lines;
            if (doc.synced && !ls.isEmpty() && ls.get(0).time >= INTRO_MIN_MS) {
                Row r = new Row();
                r.line = new LyricsDoc.Line(0, "", null, null);
                r.time = 0;
                r.end = ls.get(0).time;
                r.gap = true;
                rows.add(r);
            }
            for (LyricsDoc.Line l : ls) {
                Row r = new Row();
                r.line = l;
                r.time = l.time;
                r.end = l.end;
                r.gap = l.isGap();
                rows.add(r);
            }
        }
        laidWidth = -1;
        relayout();
        if (doc != null && doc.synced) {
            cur = indexAt(position());
            for (int i = 0; i < rows.size(); i++) rows.get(i).emph = i == cur ? 1 : 0;
            scroll = target(cur);
        } else {
            scroll = minScroll();
        }
        setContentDescription(doc == null ? null : doc.text());
        invalidate();
    }

    boolean isSynced() { return doc != null && doc.synced; }

    float textScale() { return textScale; }

    /** Sets the text size factor (clamped). keepCurrent re-centres the current line. */
    void setTextScale(float s, boolean notify) {
        s = Ease.clamp(s, MIN_SCALE, MAX_SCALE);
        if (Math.abs(s - textScale) < 0.003f) return;
        float oldTotal = Math.max(1, contentHeight);
        float frac = (scroll - minScroll()) / Math.max(1, maxScroll() - minScroll());
        textScale = s;
        laidWidth = -1;
        relayout();
        if (isSynced() && !user) {
            animStart = -1;
            scroll = target(cur);
        } else {
            scroll = clampScroll(minScroll() + frac * (maxScroll() - minScroll()));
        }
        if (oldTotal > 0) invalidate();
        if (notify) listener.onTextScale(textScale);
    }

    // ---------------------------------------------------------------- layout

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        laidWidth = -1;
        relayout();
        if (isSynced() && !user) { animStart = -1; scroll = target(cur); }
        else scroll = clampScroll(scroll);
    }

    @Override public void setPadding(int l, int t, int r, int b) {
        super.setPadding(l, t, r, b);
        laidWidth = -1;
        relayout();
        if (isSynced() && !user) { animStart = -1; scroll = target(cur); }
    }

    private void relayout() {
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        if (w <= 0 || w == laidWidth) return;
        laidWidth = w;
        boolean synced = isSynced();
        float size = (synced ? syncedSp : plainSp) * textScale;
        paint.setTextSize(size);
        paint.setTypeface(synced ? Typeface.create("sans-serif", Typeface.BOLD) : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setLetterSpacing(synced ? -0.01f : 0f);
        float gapBetween = synced ? size * 0.62f : size * 0.32f;
        float y = 0;
        for (Row r : rows) {
            if (r.gap) {
                r.layout = null;
                r.height = synced ? size * 0.9f : size * 0.55f;
                r.rtl = false;
            } else {
                r.layout = StaticLayout.Builder.obtain(r.line.text, 0, r.line.text.length(), paint, w)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(0, synced ? 1.04f : 1.15f)
                        .setIncludePad(false)
                        .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
                        .build();
                r.height = r.layout.getHeight();
                r.rtl = r.layout.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT;
            }
            r.top = y;
            y += r.height + gapBetween;
        }
        footLayout = null;
        if (footer != null && !rows.isEmpty()) {
            footTop = y + gapBetween * (synced ? 0.6f : 1.5f);
            footLayout = StaticLayout.Builder.obtain(footer, 0, footer.length(), footPaint, w).build();
            y = footTop + footLayout.getHeight();
        }
        contentHeight = y;
    }

    private int viewportHeight() { return getHeight() - getPaddingTop() - getPaddingBottom(); }

    /** Scroll that puts row i's centre at the anchor (about 40% from the top of the view). */
    private float target(int i) {
        if (rows.isEmpty()) return 0;
        Row r = rows.get(Math.max(0, Math.min(i, rows.size() - 1)));
        return r.top + r.height / 2 - (getHeight() * ANCHOR - getPaddingTop());
    }

    private float minScroll() {
        if (isSynced()) return target(0);
        return 0;
    }

    private float maxScroll() {
        if (isSynced()) return Math.max(target(rows.size() - 1), contentHeight - viewportHeight());
        return Math.max(0, contentHeight - viewportHeight() + Ui.dp(24));
    }

    private float clampScroll(float s) { return Ease.clamp(s, minScroll(), Math.max(minScroll(), maxScroll())); }

    // ---------------------------------------------------------------- time

    private int position() {
        int rp = clock.position();
        long now = SystemClock.uptimeMillis();
        if (rp != lastRp) { lastRp = rp; lastRpAt = now; }
        int pos = clock.playing() ? lastRp + (int) Math.min(now - lastRpAt, 300) : rp;
        if (seekMs >= 0) {
            if (now < seekUntil && pos < seekMs - 50) pos = seekMs;
            else seekMs = -1;
        }
        return pos;
    }

    private int indexAt(int pos) {
        int lo = 0, hi = rows.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.get(mid).time <= pos) { ans = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return ans;
    }

    // ---------------------------------------------------------------- scrolling

    private void startUser() {
        if (!isSynced()) return;
        if (!user) {
            scroll = uniformScroll(SystemClock.uptimeMillis());
            animStart = -1;
        }
        user = true;
        userUntil = SystemClock.uptimeMillis() + USER_HOLD_MS;
    }

    private void animateTo(float to, long dur, boolean stagger, int idx) {
        long now = SystemClock.uptimeMillis();
        animFrom = animStart >= 0 ? uniformScroll(now) : scroll;
        animTo = to;
        animStart = now;
        animDur = dur;
        animStagger = stagger;
        animIdx = idx;
    }

    private float uniformScroll(long now) {
        if (animStart < 0) return scroll;
        float t = Ease.clamp((now - animStart) / (float) animDur, 0, 1);
        return Ease.lerp(animFrom, animTo, Ease.OUT_CUBIC.getInterpolation(t));
    }

    /** Scroll used for row i (rows below the current one trail a little for a soft wave). */
    private float rowScroll(int i, long now) {
        if (animStart < 0) return scroll;
        long delay = 0;
        if (animStagger) delay = Math.max(0, Math.min(8, i - animIdx + 1)) * STAGGER_MS;
        float t = Ease.clamp((now - animStart - delay) / (float) animDur, 0, 1);
        return Ease.lerp(animFrom, animTo, Ease.OUT_CUBIC.getInterpolation(t));
    }

    private void tap(float y) {
        if (!isSynced() || rows.isEmpty()) return;
        long now = SystemClock.uptimeMillis();
        float gapHalf = paint.getTextSize() * 0.31f;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            float top = getPaddingTop() + r.top - rowScroll(i, now);
            if (y >= top - gapHalf && y <= top + r.height + gapHalf) {
                seekMs = r.time;
                seekUntil = now + 1500;
                flashIdx = i;
                flashAt = now;
                user = false;
                scroller.forceFinished(true);
                listener.onSeek(r.time);
                invalidate();
                return;
            }
        }
    }

    /** Lets a parent tell whether the lyrics are at the top (a drag down there closes the lyrics page). */
    @Override public boolean canScrollVertically(int direction) {
        return direction < 0 ? scroll > minScroll() + 0.5f : scroll < maxScroll() - 0.5f;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) { touching = true; scaling = false; }
        pinch.onTouchEvent(e);
        if (!pinch.isInProgress()) gestures.onTouchEvent(e);
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            touching = false;
            if (user) userUntil = SystemClock.uptimeMillis() + USER_HOLD_MS;
            if (a == MotionEvent.ACTION_UP && !scaling && scroller.isFinished() && user) invalidate();
            getParent().requestDisallowInterceptTouchEvent(false);
        } else if (a == MotionEvent.ACTION_MOVE && (user || scaling)) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        invalidate();
        return true;
    }

    // ---------------------------------------------------------------- fading edges

    @Override protected float getTopFadingEdgeStrength() { return rows.isEmpty() ? 0 : 1; }
    @Override protected float getBottomFadingEdgeStrength() { return rows.isEmpty() ? 0 : 1; }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(poll);
    }

    // ---------------------------------------------------------------- drawing

    @Override protected void onDraw(Canvas c) {
        if (rows.isEmpty()) return;
        relayout();
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 16 : Math.min(64, now - lastFrame);
        lastFrame = now;
        boolean synced = isSynced();
        boolean busy = false;
        int pos = 0;

        if (synced) {
            pos = position();
            int idx = indexAt(pos + LEAD_MS);
            if (idx != cur) {
                int old = cur;
                cur = idx;
                if (!user) {
                    boolean step = idx == old + 1;
                    animateTo(target(idx), step ? LINE_MS : JUMP_MS, step, idx);
                }
            }
            if (user && !touching && scroller.isFinished() && now >= userUntil) {
                user = false;
                animateTo(target(cur), GLIDE_MS, false, cur);
            }
            // Ease each row's emphasis towards its target.
            float k = 1 - (float) Math.exp(-dt / 140f);
            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                float want = i == cur ? 1 : 0;
                if (Math.abs(r.emph - want) > 0.002f) { r.emph += (want - r.emph) * k; busy = true; }
                else r.emph = want;
            }
            float wantBlend = user ? 1 : 0;
            if (Math.abs(userBlend - wantBlend) > 0.002f) { userBlend += (wantBlend - userBlend) * (1 - (float) Math.exp(-dt / 180f)); busy = true; }
            else userBlend = wantBlend;
        }
        if (scroller.computeScrollOffset()) {
            scroll = clampScroll(scroller.getCurrY());
            if (user) userUntil = now + USER_HOLD_MS;
            busy = true;
        }
        if (animStart >= 0) {
            long total = animDur + (animStagger ? 8 * STAGGER_MS : 0);
            if (now - animStart >= total) { scroll = animTo; animStart = -1; }
            else busy = true;
        }

        int save = c.save();
        c.clipRect(0, getPaddingTop(), getWidth(), getHeight() - getPaddingBottom());
        float left = getPaddingLeft(), width = laidWidth;
        float viewTop = 0, viewBottom = getHeight();
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            float y = getPaddingTop() + r.top - rowScroll(i, now);
            if (y > viewBottom) break;
            if (y + r.height < viewTop) continue;
            if (!synced) {
                if (!r.gap) {
                    paint.setColor(0xFFFFFFFF);
                    paint.setAlpha(Math.round(255 * PLAIN_ALPHA));
                    c.save();
                    c.translate(left, y);
                    r.layout.draw(c);
                    c.restore();
                }
                continue;
            }
            float e = r.emph;
            float flash = 0;
            if (i == flashIdx) {
                float ft = (now - flashAt) / 350f;
                if (ft < 1) { flash = 1 - ft; busy = true; } else flashIdx = -1;
            }
            float alpha = Ease.lerp(DIM_ALPHA, 1f, e);
            alpha = Math.max(alpha, Ease.lerp(DIM_ALPHA, USER_ALPHA, userBlend));
            alpha = Math.min(1, alpha + flash * 0.4f);
            float scale = Ease.lerp(DIM_SCALE, 1f, e);
            float px = r.rtl ? left + width : left;
            c.save();
            c.scale(scale, scale, px, y + r.height / 2);
            c.translate(left, y);
            if (r.gap) {
                busy |= drawDots(c, r, i == cur, pos, alpha, now);
            } else if (i == cur && r.line.hasWords()) {
                drawWords(c, r, pos, alpha);
                busy = true;
            } else {
                paint.setColor(0xFFFFFFFF);
                paint.setAlpha(Math.round(255 * alpha));
                r.layout.draw(c);
            }
            c.restore();
        }
        if (footLayout != null) {
            float y = getPaddingTop() + footTop - rowScroll(rows.size() - 1, now);
            if (y < viewBottom) {
                c.save();
                c.translate(left, y);
                footLayout.draw(c);
                c.restore();
            }
        }
        c.restoreToCount(save);

        removeCallbacks(poll);
        if (busy || user || touching || (synced && clock.playing())) postInvalidateOnAnimation();
        else if (synced) postDelayed(poll, 250); // catch seeks made elsewhere while paused
    }

    /** Word-by-word fill for the current line. */
    private void drawWords(Canvas c, Row r, int pos, float alpha) {
        StaticLayout l = r.layout;
        LyricsDoc.Line line = r.line;
        paint.setColor(0xFFFFFFFF);
        paint.setAlpha(Math.round(255 * Math.min(alpha, 0.42f)));
        l.draw(c);
        paint.setAlpha(Math.round(255 * alpha));
        int n = line.wordStart.length;
        int textLen = line.text.length();
        for (int k = 0; k < n; k++) {
            int t0 = line.wordTime[k];
            if (pos < t0) break;
            int t1 = k + 1 < n ? line.wordTime[k + 1] : Math.min(r.end, t0 + 1500);
            float p = t1 <= t0 ? 1 : Ease.clamp((pos - t0) / (float) (t1 - t0), 0, 1);
            int s = line.wordStart[k];
            int e = k + 1 < n ? line.wordStart[k + 1] : textLen;
            if (s >= e) continue;
            int l0 = l.getLineForOffset(s), l1 = l.getLineForOffset(e - 1);
            // Total width of the word's pieces (it may wrap over lines).
            float total = 0;
            for (int ln = l0; ln <= l1; ln++) total += Math.abs(segEnd(l, ln, e) - segStart(l, ln, s, l0));
            float fill = total * p;
            for (int ln = l0; ln <= l1 && fill > 0; ln++) {
                float xa = segStart(l, ln, s, l0), xb = segEnd(l, ln, e);
                float w = Math.abs(xb - xa);
                float use = Math.min(w, fill);
                fill -= use;
                float top = l.getLineTop(ln), bottom = l.getLineBottom(ln);
                c.save();
                if (xb >= xa) c.clipRect(xa, top, xa + use, bottom);
                else c.clipRect(xa - use, top, xa, bottom);
                l.draw(c);
                c.restore();
            }
        }
    }

    private static float segStart(StaticLayout l, int ln, int s, int firstLine) {
        if (ln == firstLine) return l.getPrimaryHorizontal(s);
        return l.getParagraphDirection(ln) == Layout.DIR_RIGHT_TO_LEFT ? l.getLineRight(ln) : l.getLineLeft(ln);
    }

    private static float segEnd(StaticLayout l, int ln, int e) {
        if (e < l.getLineEnd(ln) && l.getLineForOffset(e) == ln) return l.getPrimaryHorizontal(e);
        return l.getParagraphDirection(ln) == Layout.DIR_RIGHT_TO_LEFT ? l.getLineLeft(ln) : l.getLineRight(ln);
    }

    /** Three dots for an instrumental gap; they fill up and breathe while current. Returns true if animating. */
    private boolean drawDots(Canvas c, Row r, boolean current, int pos, float alpha, long now) {
        float size = paint.getTextSize();
        float rad = size * 0.11f, step = rad * 3.4f;
        float cy = r.height / 2;
        float progress = 0;
        float breathe = 1;
        if (current) {
            int len = Math.max(1, r.end - r.time);
            progress = Ease.clamp((pos - r.time) / (float) len, 0, 1);
            breathe = 1 + 0.12f * (float) Math.sin(now / 420.0 * Math.PI);
        }
        float startX = r.rtl ? laidWidth - rad : rad;
        for (int d = 0; d < 3; d++) {
            float fill = current ? Ease.clamp(progress * 3 - d, 0, 1) : 0;
            float a = current ? Ease.lerp(0.35f, 1f, fill) : alpha;
            dotPaint.setAlpha(Math.round(255 * Math.min(a, alpha + 0.3f)));
            float x = startX + (r.rtl ? -d : d) * step;
            c.drawCircle(x, cy, rad * (current ? Ease.lerp(0.85f, 1.05f, fill) * breathe : 1), dotPaint);
        }
        return current;
    }
}
