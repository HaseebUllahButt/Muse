package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

/**
 * Floating bottom nav card (spec 6.1, 6.2, 2.6): a 4-button row and, above it, the mini player row with a swipe pager.
 * The view is always as tall as the two-row card (96 dp); with setMiniVisible(0) the visible card shrinks to one row
 * and the empty space above lets touches through. Add it with layoutParams(): 8 dp side and bottom margins.
 */
public class NavCardView extends View {
    public static final int NAV_LIBRARY = 0, NAV_EQ = 1, NAV_SEARCH = 2, NAV_MENU = 3;

    /** User actions. */
    public interface Listener {
        /** A bottom button was tapped (NAV_LIBRARY, NAV_EQ, NAV_SEARCH, NAV_MENU). */
        void onNavButton(int which);
        /** Mini row tapped: open the player. */
        void onMiniTap();
        /** Mini row long-pressed: open the current track's category list. */
        void onMiniLongPress();
        /** Swiped to the previous (-1) or next (+1) track; called when the page lands. */
        void onMiniTrackSelected(int direction);
        /** Over-swiped past the end: previous (-1) or next (+1) category. */
        void onMiniCategory(int direction);
        /** Play/pause tapped. */
        void onMiniToggle();
        /** Swipe-up progress 0..1 while the finger is down. */
        void onExpandProgress(float p);
        /** Swipe-up released: commit = expand, else snap back. */
        void onExpandRelease(boolean commit);
    }

    /** Track list for the swipe pages; same shape as CoverPagerView.Source so one adapter can serve both. */
    public interface Source {
        /** Number of tracks in the current list. */
        int count();
        /** Index of the current track. */
        int current();
        /** Title of track i. */
        String title(int i);
        /** Artist line of track i; null or empty hides it. */
        String subtitle(int i);
        /** Loads art for track i (about sizePx square); cb may run now or later on any thread, null = no art. */
        void loadArt(int i, int sizePx, java.util.function.Consumer<Bitmap> cb);
        /** Name of the next (+1) or previous (-1) category, or null if there is none. */
        String categoryName(int direction);
    }

    private static final int[] PRESSED = {android.R.attr.state_pressed, android.R.attr.state_enabled};
    private static final int[] IDLE = {android.R.attr.state_enabled};
    private static final LinearInterpolator LINEAR = new LinearInterpolator();
    private static final long ICON_IN_MS = 150, ICON_OUT_MS = 250;
    private static final int T_NONE = 0, T_BUTTON = 1, T_PLAY = 2, T_MINI = 3, T_PAGER = 4, T_EXPAND = 5, T_IGNORE = 6;

    // sizes (phone bucket)
    private final float rowH = Ui.dp(52), miniH = Ui.dp(48), overlap = Ui.dp(4), radius = Ui.dp(28);
    private final float fullH = miniH + rowH - overlap;
    private final int navIconPx = Ui.dpi(32);
    private final float miniPadLeft = Ui.dp(6), artMargin = Ui.dp(10), artSize = Ui.dp(36), artR = Ui.dp(12);
    private final float textGap = Ui.dp(10), textRight = Ui.dp(64);
    private final float playW = Ui.dp(60), playH = Ui.dp(48), playRight = Ui.dp(3);
    /** [proposed] Play/pause glyph size in the mini row. */
    private final int playIconPx = Ui.dpi(28);
    private final float pillPadH = Ui.dp(16), pillPadV = Ui.dp(4), pillR = Ui.dp(24);

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint artistPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint noArt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint pillText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF(), artRect = new RectF();

    private final Icons.IconDrawable[] navIcons = new Icons.IconDrawable[4];
    private final RippleDrawable[] navRipples = new RippleDrawable[4];
    private final Icons.IconDrawable playIcon, pauseIcon, songIcon;
    private final RippleDrawable playRipple, miniRipple;

    /** Pages for offsets -1, 0, +1. */
    private final Page[] pages = {new Page(), new Page(), new Page()};
    private float pos; // page position, 0 = current, +1 = next fully shown
    private int settleTarget;
    private final NavAnim settle, miniAnim, iconAnim;
    private float miniFrac = 1f;
    private float miniArtAlpha = 1f;

    private boolean playing;
    private float playA = 1f, pauseA = 0f, crossInStart, crossOutStart;

    private Listener listener;
    private Source source;
    private int expandDistance;

    // touch
    private final int slop, minFling, maxFling;
    private VelocityTracker vt;
    private int touch = T_NONE, button = -1;
    private float downX, downY, lastX;
    private boolean longFired;
    private String pillLabel;
    private int pillDir;
    private final Runnable longPress = () -> {
        if (touch != T_MINI) return;
        longFired = true;
        touch = T_IGNORE;
        unpress(miniRipple());
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener != null) listener.onMiniLongPress();
    };
    private final Runnable landAction = this::land;

    private static final class Page {
        String title, artist, tTitle, tArtist;
        final LibArtPainter art = new LibArtPainter();
        boolean exists;
        int index = -1, gen;

        void set(String t, String a, Bitmap b) { title = t; artist = a; art.setBitmap(b); exists = true; }
    }

    public NavCardView(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        minFling = ViewConfiguration.get(c).getScaledMinimumFlingVelocity();
        maxFling = ViewConfiguration.get(c).getScaledMaximumFlingVelocity();

        bg.setColor(Ui.NAV_CARD);
        titlePaint.setTextSize(Ui.dp(13));
        titlePaint.setColor(Ui.TEXT_PRIMARY);
        artistPaint.setTextSize(Ui.dp(12));
        artistPaint.setColor(Ui.TEXT_PRIMARY);
        noArt.setColor(Ui.NO_ART_BG);
        pillBg.setColor(0xFF000000);
        pillText.setTextSize(Ui.dp(11.5f));
        pillText.setTypeface(Typeface.DEFAULT_BOLD);
        pillText.setColor(Ui.TEXT_PRIMARY);
        pillText.setTextAlign(Paint.Align.CENTER);

        int[] types = {Icons.LIBRARY, Icons.EQ, Icons.SEARCH, Icons.MENU};
        ColorStateList rc = ColorStateList.valueOf(Ui.RIPPLE);
        for (int i = 0; i < 4; i++) {
            navIcons[i] = Icons.make(c, types[i], Ui.TEXT_PRIMARY, 32);
            navRipples[i] = new RippleDrawable(rc, null, null); // unbounded, clipped by the card
            navRipples[i].setRadius(Math.round(Ui.dp(28)));
            navRipples[i].setCallback(this);
        }
        playIcon = Icons.make(c, Icons.PLAY, Ui.TEXT_PRIMARY, 28);
        pauseIcon = Icons.make(c, Icons.PAUSE, Ui.TEXT_PRIMARY, 28);
        songIcon = Icons.make(c, Icons.SONG, Ui.TEXT_DISABLED, 20);
        GradientDrawable playMask = new GradientDrawable();
        playMask.setColor(0xFFFFFFFF);
        playMask.setCornerRadius(Ui.dp(24));
        playRipple = new RippleDrawable(rc, null, playMask);
        playRipple.setCallback(this);
        miniRipple = new RippleDrawable(rc, null, new ColorDrawable(0xFFFFFFFF));
        miniRipple.setCallback(this);

        settle = new NavAnim(0, 650, Ease.OUT_CUBIC, () -> { pos = settle().value; invalidate(); });
        miniAnim = new NavAnim(1, 250, Ease.DECEL2, () -> applyMini(miniAnim().value));
        iconAnim = new NavAnim(0, ICON_OUT_MS, LINEAR, this::onIconFrame);

        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, Math.round(cardTop()), v.getWidth(), v.getHeight(), radius);
            }
        });
        setClipToOutline(true);
        setElevation(Ui.dp(1.25f));
        pages[1].exists = true;
    }

    private NavAnim settle() { return settle; }
    private NavAnim miniAnim() { return miniAnim; }
    private RippleDrawable miniRipple() { return miniRipple; }

    // ---------------- public API ----------------

    /** Layout params for a FrameLayout parent: full width, bottom, 8 dp sides and 8 dp + extraBottomPx below. */
    public static FrameLayout.LayoutParams layoutParams(int extraBottomPx) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int m = Ui.dpi(8);
        lp.setMargins(m, 0, m, m + extraBottomPx);
        return lp;
    }

    /** Sets the action listener. */
    public void setListener(Listener l) { listener = l; }

    /** Sets where the swipe pages get their neighbour tracks and category names. */
    public void setSource(Source s) { source = s; }

    /** Sets the current track shown in the mini row. */
    public void setTrack(String title, String artist, Bitmap art) {
        pages[1].set(title, artist, art);
        ellipsize(pages[1]);
        invalidate();
    }

    /** Sets play state; the mini icon cross-fades (new icon in over 150 ms, old out over 250 ms). */
    public void setPlaying(boolean p) {
        if (p == playing) return;
        playing = p;
        if (!isAttachedToWindow() || !isShown()) {
            iconAnim.cancel();
            playA = p ? 0 : 1;
            pauseA = p ? 1 : 0;
            invalidate();
            return;
        }
        crossInStart = p ? pauseA : playA;
        crossOutStart = p ? playA : pauseA;
        iconAnim.start(0, 1, ICON_OUT_MS, LINEAR, null);
    }

    /** 1 = two rows (library scene), 0 = button row only (player scene); in between the mini row fades and the card shrinks. */
    public void setMiniVisible(float f) {
        miniAnim.cancel();
        applyMini(f);
    }

    /** Animates the mini row in (250 ms) or out (500 ms) with decelerate(2), as in spec 3.4. */
    public void animateMiniVisible(boolean show) {
        miniAnim.start(miniFrac, show ? 1 : 0, show ? 250 : 500, Ease.DECEL2, null);
    }

    /** Writes where the mini-player art sits, in this view's coordinates (for the shared cover move). */
    public void getMiniArtRect(RectF out) { out.set(artRect); }

    /** Alpha of the current track's mini art (0..1); the scene change hides it while the big cover flies in. */
    public void setMiniArtAlpha(float a) {
        a = Ease.clamp(a, 0, 1);
        if (a == miniArtAlpha) return;
        miniArtAlpha = a;
        invalidate();
    }

    /** Current mini row fraction. */
    public float getMiniVisible() { return miniFrac; }

    /** Visible card height in px for the current mini fraction (52 dp to 96 dp). */
    public int getCardHeight() { return Math.round(cardH()); }

    /** Finger travel (px) that equals a full swipe-up expand; default is half the screen height. */
    public void setExpandDistance(int px) { expandDistance = px; }

    // ---------------- layout ----------------

    private float cardH() { return Ease.lerp(rowH, fullH, miniFrac); }
    private float cardTop() { return getHeight() - cardH(); }
    private float buttonTop() { return getHeight() - rowH; }
    private float pagesRight() { return getWidth() - playRight - playW; }

    private void applyMini(float f) {
        f = Ease.clamp(f, 0, 1);
        if (f == miniFrac) return;
        miniFrac = f;
        invalidateOutline();
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), wSpec), Math.round(fullH));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float bt = h - rowH, cw = w / 4f;
        for (int i = 0; i < 4; i++) {
            int cx = Math.round(cw * (i + 0.5f)), cy = Math.round(bt + rowH / 2f);
            navIcons[i].setBounds(cx - navIconPx / 2, cy - navIconPx / 2, cx - navIconPx / 2 + navIconPx, cy - navIconPx / 2 + navIconPx);
            navRipples[i].setBounds(Math.round(cw * i), Math.round(bt), Math.round(cw * (i + 1)), h);
        }
        int pl = Math.round(w - playRight - playW), pt = Math.round((miniH - playH) / 2f);
        playRipple.setBounds(pl, pt, Math.round(pl + playW), Math.round(pt + playH));
        int px = Math.round(pl + playW / 2f - playIconPx / 2f), py = Math.round(miniH / 2f - playIconPx / 2f);
        playIcon.setBounds(px, py, px + playIconPx, py + playIconPx);
        pauseIcon.setBounds(px, py, px + playIconPx, py + playIconPx);
        miniRipple.setBounds(0, 0, Math.round(pagesRight()), Math.round(miniH));
        float al = miniPadLeft + artMargin, at = (miniH - artSize) / 2f;
        artRect.set(al, at, al + artSize, at + artSize);
        int is = Ui.dpi(20);
        songIcon.setBounds(Math.round(artRect.centerX() - is / 2f), Math.round(artRect.centerY() - is / 2f),
                Math.round(artRect.centerX() - is / 2f) + is, Math.round(artRect.centerY() - is / 2f) + is);
        for (Page p : pages) ellipsize(p);
        invalidateOutline();
    }

    private float textLeft() { return artRect.right + textGap; }

    private void ellipsize(Page p) {
        float avail = getWidth() - textLeft() - textRight;
        if (avail <= 0) { p.tTitle = p.tArtist = null; return; }
        p.tTitle = p.title == null || p.title.isEmpty() ? null
                : TextUtils.ellipsize(p.title, titlePaint, avail, TextUtils.TruncateAt.END).toString();
        p.tArtist = p.artist == null || p.artist.isEmpty() ? null
                : TextUtils.ellipsize(p.artist, artistPaint, avail, TextUtils.TruncateAt.END).toString();
    }

    @Override protected boolean verifyDrawable(Drawable who) {
        if (who == playRipple || who == miniRipple) return true;
        for (Drawable d : navRipples) if (d == who) return true;
        return super.verifyDrawable(who);
    }

    @Override public void jumpDrawablesToCurrentState() {
        super.jumpDrawablesToCurrentState();
        playRipple.jumpToCurrentState();
        miniRipple.jumpToCurrentState();
        for (Drawable d : navRipples) d.jumpToCurrentState();
    }

    // ---------------- drawing ----------------

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float top = cardTop();
        c.drawRect(0, top, w, h, bg);
        if (miniFrac > 0.004f) drawMini(c, w);
        for (int i = 0; i < 4; i++) {
            navRipples[i].draw(c);
            navIcons[i].draw(c);
        }
    }

    private void drawMini(Canvas c, int w) {
        int a = Math.round(255 * miniFrac);
        titlePaint.setAlpha(a);
        artistPaint.setAlpha(a);
        noArt.setAlpha(a);
        songIcon.setAlpha(a);

        int save = c.save();
        c.clipRect(0, 0, pagesRight(), miniH);
        miniRipple.draw(c);
        for (int k = -1; k <= 1; k++) {
            float d = k - pos;
            if (Math.abs(d) >= 1f) continue;
            Page p = pages[k + 1];
            if (!p.exists) continue;
            int s2 = c.save();
            c.translate(d * w, 0);
            drawPage(c, p, a, k == 0 ? miniArtAlpha : 1f);
            c.restoreToCount(s2);
        }
        c.restoreToCount(save);

        float maxPos = pages[2].exists ? 1 : 0, minPos = pages[0].exists ? -1 : 0;
        if (pos > maxPos) drawPill(c, w, 1, pos - maxPos, a);
        else if (pos < minPos) drawPill(c, w, -1, minPos - pos, a);

        playRipple.draw(c);
        playIcon.setAlpha(Math.round(a * playA));
        pauseIcon.setAlpha(Math.round(a * pauseA));
        if (playA > 0.004f) playIcon.draw(c);
        if (pauseA > 0.004f) pauseIcon.draw(c);
    }

    private void drawPage(Canvas c, Page p, int a, float artAlpha) {
        int aa = Math.round(a * artAlpha);
        if (aa <= 0) {
            // hidden: the big cover is flying into this spot
        } else if (p.art.has()) {
            p.art.draw(c, artRect, artR, aa);
        } else {
            noArt.setAlpha(aa);
            songIcon.setAlpha(aa);
            c.drawRoundRect(artRect, artR, artR, noArt);
            songIcon.draw(c);
        }
        float x = textLeft(), mid = miniH / 2f;
        if (p.tTitle != null) {
            float y = p.tArtist != null ? mid - titlePaint.descent() : mid - (titlePaint.ascent() + titlePaint.descent()) / 2f;
            c.drawText(p.tTitle, x, y, titlePaint);
        }
        if (p.tArtist != null) c.drawText(p.tArtist, x, mid - artistPaint.ascent(), artistPaint);
    }

    private void drawPill(Canvas c, int w, int dir, float over, int a) {
        if (pillLabel == null || pillDir != dir) return;
        float tw = pillText.measureText(pillLabel);
        float pw = tw + 2 * pillPadH, ph = pillText.descent() - pillText.ascent() + 2 * pillPadV;
        float gap = over * w, margin = Ui.dp(4);
        float cx = dir > 0 ? Math.min(w - gap / 2f, pagesRight() - pw / 2f - margin)
                : Math.max(gap / 2f, pw / 2f + margin);
        float cy = miniH / 2f;
        float pa = Ease.clamp(gap / pw, 0, 1) * a / 255f;
        pillBg.setAlpha(Math.round(255 * pa));
        pillText.setAlpha(Math.round(255 * pa));
        rect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f);
        float r = Math.min(pillR, ph / 2f);
        c.drawRoundRect(rect, r, r, pillBg);
        c.drawText(pillLabel, cx, cy - (pillText.ascent() + pillText.descent()) / 2f, pillText);
    }

    private void onIconFrame() {
        float t = iconAnim.value, ms = t * ICON_OUT_MS;
        float in = crossInStart + (1 - crossInStart) * Math.min(1f, ms / ICON_IN_MS);
        float out = crossOutStart * (1 - t);
        if (playing) { pauseA = in; playA = out; } else { playA = in; pauseA = out; }
        invalidate();
    }

    // ---------------- pager ----------------

    private int loadGen;

    private void loadNeighbours() {
        int gen = ++loadGen;
        int n = source != null ? source.count() : 0, cur = source != null ? source.current() : -1;
        for (int k = -1; k <= 1; k += 2) {
            Page p = pages[k + 1];
            int i = cur + k;
            p.art.setBitmap(null);
            if (cur >= 0 && i >= 0 && i < n) {
                p.set(source.title(i), source.subtitle(i), null);
                p.index = i;
                p.gen = gen;
                ellipsize(p);
                final Page page = p;
                source.loadArt(i, Math.round(artSize), b -> deliverArt(page, i, gen, b));
            } else {
                p.exists = false;
                p.index = -1;
            }
        }
        pillLabel = null;
    }

    private void deliverArt(Page p, int index, int gen, Bitmap b) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            post(() -> deliverArt(p, index, gen, b));
            return;
        }
        if (p.index != index || p.gen != gen || !p.exists) return;
        if (p.art.setBitmap(b)) invalidate();
    }

    private void dragBy(float dxPx) {
        int w = getWidth();
        if (w == 0) return;
        float dPos = -dxPx / w;
        float maxPos = pages[2].exists ? 1 : 0, minPos = pages[0].exists ? -1 : 0;
        float np = pos + dPos;
        if (maxPos == 0 && (pos > 0 || np > 0)) np = pos + dPos * NavMath.resist(Math.max(0, pos));
        else if (minPos == 0 && (pos < 0 || np < 0)) np = pos + dPos * NavMath.resist(Math.max(0, -pos));
        pos = Ease.clamp(np, -1, 1);
        if (pos > maxPos) ensurePill(1, w);
        else if (pos < minPos) ensurePill(-1, w);
        invalidate();
    }

    /** Builds the category pill text once per gesture and direction (kept out of onDraw). */
    private void ensurePill(int dir, int w) {
        if (pillLabel != null && pillDir == dir) return;
        String name = source != null ? source.categoryName(dir) : null;
        String text = name != null ? name : dir > 0 ? "No next category" : "No previous category";
        pillLabel = TextUtils.ellipsize(text, pillText, w * 0.6f, TextUtils.TruncateAt.END).toString();
        pillDir = dir;
    }

    private void release(float vxPxPerSec) {
        float v = -vxPxPerSec; // along pos
        float maxPos = pages[2].exists ? 1 : 0, minPos = pages[0].exists ? -1 : 0;
        if (maxPos == 0 && pos > 0.0001f) {
            if (NavMath.isCategoryChange(pos)) fireCategory(1);
            settleTo(0, v);
            return;
        }
        if (minPos == 0 && pos < -0.0001f) {
            if (NavMath.isCategoryChange(-pos)) fireCategory(-1);
            settleTo(0, v);
            return;
        }
        int t = NavMath.releaseTarget(pos, v);
        t = (int) Ease.clamp(t, minPos, maxPos);
        settleTo(t, v);
    }

    private void fireCategory(int dir) {
        if (source != null && source.categoryName(dir) != null && listener != null) listener.onMiniCategory(dir);
    }

    private void settleTo(int target, float v) {
        settleTarget = target;
        float rem = (target - pos) * getWidth();
        boolean same = v != 0 && Math.signum(v) == Math.signum(target - pos);
        long ms = NavMath.settleMillis(rem, v, same);
        settle.start(pos, target, ms, Ease.OUT_CUBIC, landAction);
    }

    private void land() {
        int t = settleTarget;
        settleTarget = 0;
        pos = 0;
        if (t != 0) {
            Page old = pages[1 - t], cur = pages[1], nb = pages[1 + t];
            // rotate so the landed page becomes current; the far slot is refreshed on the next drag
            pages[1] = nb;
            pages[1 - t] = cur;
            pages[1 + t] = old;
            old.exists = false;
            old.index = -1;
            old.art.setBitmap(null);
            if (listener != null) listener.onMiniTrackSelected(t);
        }
        pillLabel = null;
        invalidate();
    }

    // ---------------- touch ----------------

    private void press(Drawable d, float x, float y) { d.setHotspot(x, y); d.setState(PRESSED); }
    private void unpress(Drawable d) { d.setState(IDLE); }

    private int expandDist() {
        return expandDistance > 0 ? expandDistance : getResources().getDisplayMetrics().heightPixels / 2;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (y < cardTop()) return false;
            if (vt == null) vt = VelocityTracker.obtain(); else vt.clear();
            vt.addMovement(e);
            downX = lastX = x;
            downY = y;
            longFired = false;
            touch = T_NONE;
            boolean inMini = miniFrac > 0.5f && y < miniH;
            if (inMini && x >= pagesRight()) {
                touch = T_PLAY;
                press(playRipple, x, y);
            } else if (inMini) {
                if (settle.running()) {
                    settle.cancel(); // catch the page mid-settle and keep dragging
                    touch = T_PAGER;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                } else {
                    touch = T_MINI;
                    press(miniRipple, x, y);
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                }
            } else {
                button = Math.min(3, Math.max(0, (int) (x / (getWidth() / 4f))));
                touch = T_BUTTON;
                press(navRipples[button], x, y);
            }
            return true;
        }
        if (vt != null) vt.addMovement(e);
        switch (action) {
            case MotionEvent.ACTION_MOVE: {
                float dx = x - downX, dy = y - downY;
                boolean past = Math.abs(dx) > slop || Math.abs(dy) > slop;
                if (touch == T_MINI && past) {
                    removeCallbacks(longPress);
                    unpress(miniRipple);
                    if (Math.abs(dy) > Math.abs(dx)) touch = dy < 0 ? T_EXPAND : T_IGNORE;
                    else { touch = T_PAGER; lastX = x; if (pos == 0) loadNeighbours(); }
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (touch == T_PAGER) {
                    dragBy(x - lastX);
                    lastX = x;
                } else if (touch == T_EXPAND) {
                    if (listener != null) listener.onExpandProgress(Ease.clamp((downY - y) / expandDist(), 0, 1));
                } else if ((touch == T_BUTTON || touch == T_PLAY) && past) {
                    unpress(touch == T_PLAY ? playRipple : navRipples[button]);
                    touch = T_IGNORE;
                } else if (touch == T_BUTTON) {
                    navRipples[button].setHotspot(x, y);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                vt.computeCurrentVelocity(1000, maxFling);
                float vx = vt.getXVelocity(), vy = vt.getYVelocity();
                removeCallbacks(longPress);
                switch (touch) {
                    case T_MINI:
                        unpress(miniRipple);
                        if (!longFired && listener != null) listener.onMiniTap();
                        break;
                    case T_PLAY:
                        unpress(playRipple);
                        if (listener != null) listener.onMiniToggle();
                        break;
                    case T_BUTTON:
                        unpress(navRipples[button]);
                        if (listener != null) listener.onNavButton(button);
                        break;
                    case T_PAGER:
                        release(Math.abs(vx) >= minFling ? vx : 0);
                        break;
                    case T_EXPAND: {
                        float p = Ease.clamp((downY - y) / expandDist(), 0, 1);
                        boolean commit = NavMath.commit(p, -vy / Ui.density);
                        if (listener != null) listener.onExpandRelease(commit);
                        break;
                    }
                    default:
                        break;
                }
                touch = T_NONE;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                unpress(miniRipple);
                unpress(playRipple);
                if (button >= 0) unpress(navRipples[button]);
                if (touch == T_PAGER) release(0);
                else if (touch == T_EXPAND && listener != null) listener.onExpandRelease(false);
                touch = T_NONE;
                return true;
            default:
                return true;
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(longPress);
        if (vt != null) { vt.recycle(); vt = null; }
    }
}
