package dev.player.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.AnimationUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Square album-art pager for the player screen (spec 1.2 item 2, 1.3, 2.1-2.4, 3.1).
 * Pure UI: data comes from a {@link Source}, user actions go to a {@link Listener}.
 * The square is min(width, height) inside the padding, centred; the art sits 8 dp inside it.
 */
public class CoverPagerView extends View {

    /** Data for the pager. Called on the main thread. */
    public interface Source {
        /** Number of tracks in the current list. */
        int count();
        /** Index of the current track. */
        int current();
        /** Title of track i. */
        String title(int i);
        /** Second line of track i; null or empty hides its pill. */
        String subtitle(int i);
        /** Load art for track i (about sizePx square); cb may run now or later on any thread, null = no art, may be called again with hi-res. */
        void loadArt(int i, int sizePx, Consumer<Bitmap> cb);
        /** Name of the next (+1) or previous (-1) category, or null if there is none. */
        String categoryName(int direction);
        /** True if swipe up has a target (lyrics); false gives the rubber band. */
        boolean hasLyrics();
    }

    /** User actions. Called on the main thread. */
    public interface Listener {
        /** User swiped to track index (direction +1 next, -1 previous); called on release, before the settle ends. */
        void onTrackSelected(int index, int direction);
        /** User swiped past the end by 0.6 page: switch to the next (+1) or previous (-1) category, then call notifyChanged(). */
        void onCategory(int direction);
        /** Tap on the cover (open the track source list). */
        void onTap();
        /** Long press on the cover (track menu). */
        void onLongPress();
        /** Swipe down committed (open the track source list). */
        void onSwipeDown();
        /** Swipe up committed (lyrics). */
        void onSwipeUp();
        /** Page position minus the current index; +0.3 = 30% of the way to the next track. */
        void onPageOffset(float offset);
        /** Vertical drag progress -1..1 (down positive); runs to +-1 on commit, back to 0 on cancel. */
        void onVerticalProgress(float progress);
        /** The page settle (or jump) animation finished and the covers are still: heavy work can run now without a hitch. */
        default void onSettled() { }
        /** Tap on the lyrics button (bottom-right of the cover). */
        default void onLyricsButton() { }
        /** Tap on the three-dot button (bottom-right of the cover); same menu as a long press. */
        default void onMenuButton() { }
    }

    private static final int SLOTS = 6;
    private static final int CAT_NONE = 0, CAT_OUT = 1, CAT_WAIT = 2, CAT_IN = 3;
    private static final int DRAG_NONE = 0, DRAG_H = 1, DRAG_V = 2, DRAG_IGNORE = 3;
    private static final int MODE_PAGE = 0, MODE_CAT_OUT = 1, MODE_CAT_IN = 2;
    private static final int V_PROGRESS = 0, V_RUBBER = 1;
    private static final float PAUSED_SCALE = 0.975f;
    private static final long PLAY_MS = 320, JUMP_MS = 550, ART_FADE_MS = 200, HIRES_FADE_MS = 300;
    private static final long CAT_IN_MS = 350, CAT_WAIT_MS = 1500;
    private static final long V_COMMIT_MS = 250, V_CANCEL_MS = 500;
    private static final float SHADOW_ALPHA = 0.30f, SHADOW_SCALE = 0.25f;
    private static final String NOTE = "♪";

    /**
     * Smoothness: while a cover is tilted, Skia cannot draw rounded rects or text with its fast paths
     * (perspective), so it rasterises masks on the CPU every frame. Instead each slot gets ready-made
     * bitmaps on this thread (rounded art at display size, the title/artist pills), copied to GPU memory
     * here, so a swipe frame is only a few textured quads and nothing is uploaded mid-swipe.
     */
    private static final ExecutorService PREP = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE);
            r.run();
        }, "cover-prep");
        t.setDaemon(true);
        return t;
    });
    /** Transparent border around ready-made bitmaps, so their edges stay smooth when tilted. */
    private static final int PREP_PAD = 2;

    // Sizes (spec 1.2, 1.3, 2.2).
    private final float inset = Ui.dp(8f);
    private final float radius = Ui.dp(18.75f);
    private final float textMargin = Ui.dp(18f);
    private final float pillPadH = Ui.dp(12f), pillPadV = Ui.dp(8f), pillRadius = Ui.dp(24f), lineGap = Ui.dp(1f);
    private final float catPadH = Ui.dp(20f), catPadV = Ui.dp(8f), catEdge = Ui.dp(8f);
    private final float shadowDy = Ui.dp(1.5f), shadowBlur = Ui.dp(6f);
    private float endInset = Ui.dp(18f);
    // Cover buttons (spec 1.2): 40 dp round pills drawn at 0.9 scale, 18 dp from the right and bottom.
    private final float btnSize = Ui.dp(40f), btnScale = 0.9f, btnGap = Ui.dp(6f), btnIcon = Ui.dp(22f);
    private static final int BTN_NONE = -1, BTN_LYRICS = 0, BTN_MENU = 1;
    private final RectF[] btnRects = {new RectF(), new RectF()};
    private final Icons.IconDrawable[] btnIcons = new Icons.IconDrawable[2];
    private final Paint btnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int btnDown = BTN_NONE;
    private boolean buttonsOn = true, lyricsDot;
    private float overlayFade = 1f;
    // Title marquee (spec 1.3): long titles scroll instead of being cut, while playing.
    private static final float MARQUEE_DP_S = 32f;
    private static final long MARQUEE_PAUSE_MS = 1800;
    private boolean marqueeOn;
    private long marqueeStart;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Camera camera = new Camera();
    private final Matrix matrix = new Matrix();
    private final RectF imgRect = new RectF();
    private final RectF tmp = new RectF();
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint catPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint notePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint catPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics titleFm = new Paint.FontMetrics();
    private final Paint.FontMetrics subFm = new Paint.FontMetrics();
    private final Paint.FontMetrics catFm = new Paint.FontMetrics();
    private final Paint.FontMetrics noteFm = new Paint.FontMetrics();
    private Bitmap shadowBmp;
    private float shadowPad;
    private final Paint prepPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private int prepSize, layoutStamp;
    private Bitmap placeholderPrep;
    private static boolean warmed;
    // Copies used only on the PREP thread.
    private final TextPaint wTitle, wSub;
    private final Paint wPill;

    private final Slot[] slots = new Slot[SLOTS];
    private final Slot outgoing = new Slot();
    private boolean outgoingValid;
    private Slot bindingSlot;
    private long useClock;
    private final int[] drawIdx = new int[4];

    private Source source;
    private Listener listener;
    private int count, curIndex;
    private float pos;
    private float size, sqL, sqT, page;
    private float playScale = PAUSED_SCALE;

    // Category pill and category change.
    private int catTextSide;
    private String catText = "";
    private float catTextW;
    private int catState = CAT_NONE, catDir;
    private float catP;
    private boolean catReady;

    // Vertical drag.
    private float vertProgress, rubber, vStartY;
    private float lastOffset = Float.NaN, lastVert;
    private boolean upTarget, vertCommitting;

    // Touch.
    private final int touchSlop, maxFling;
    private VelocityTracker tracker;
    private int dragMode = DRAG_NONE, activeId;
    private float downX, downY, lastX, lastY;
    private boolean longFired, caught;
    private final Runnable longPress = this::fireLongPress;
    private final Runnable catTimeout = () -> { if (catState == CAT_WAIT) startCatIn(-catDir); };

    // Animators (reused).
    private final ValueAnimator posAnim = ValueAnimator.ofFloat(0f, 1f);
    private int posMode;
    private float posFrom, posTo;
    private boolean posCanceled;
    private final ValueAnimator vertAnim = ValueAnimator.ofFloat(0f, 1f);
    private int vertMode;
    private float vertFrom, vertTo;
    private boolean vertCanceled;
    private final ValueAnimator playAnim = ValueAnimator.ofFloat(0f, 1f);
    private float playFrom, playTo;

    /** Creates the view in code. */
    public CoverPagerView(Context c) { this(c, null); }

    /** Creates the view from XML. */
    public CoverPagerView(Context c, AttributeSet a) {
        super(c, a);
        ViewConfiguration vc = ViewConfiguration.get(c);
        touchSlop = vc.getScaledTouchSlop();
        maxFling = vc.getScaledMaximumFlingVelocity();
        for (int i = 0; i < SLOTS; i++) slots[i] = new Slot();

        // Large camera distance (same as View.setCameraDistance(10000)).
        int dpi = c.getResources().getDisplayMetrics().densityDpi;
        camera.setLocation(0f, 0f, -10000f / Math.max(1, dpi));

        shadowPaint.setColor(0xFF000000);
        placeholderPaint.setColor(Ui.SURFACE);
        pillPaint.setColor(Ui.TEXT_PILL);
        catPillPaint.setColor(Ui.SURFACE);
        notePaint.setColor(Ui.TEXT_DISABLED);
        notePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setColor(Ui.TEXT_PRIMARY);
        titlePaint.setTextSize(Ui.dp(16.5f));
        titlePaint.setTypeface(Typeface.DEFAULT_BOLD);
        subPaint.setColor(Ui.TEXT_PRIMARY);
        subPaint.setTextSize(Ui.dp(14.5f));
        catPaint.setColor(Ui.TEXT_PRIMARY);
        catPaint.setTextSize(Ui.dp(13f));
        catPaint.setTypeface(Typeface.DEFAULT_BOLD);
        btnPaint.setColor(Ui.TEXT_PILL);
        btnDotPaint.setColor(0xFFFFFFFF);
        btnIcons[BTN_LYRICS] = Icons.make(c, Icons.LYRICS, Ui.TEXT_PRIMARY, 22);
        btnIcons[BTN_MENU] = Icons.make(c, Icons.MORE, Ui.TEXT_PRIMARY, 22);
        endInset = Ui.dp(18f) + 2f * btnSize * btnScale + btnGap + Ui.dp(8f);
        titlePaint.getFontMetrics(titleFm);
        subPaint.getFontMetrics(subFm);
        catPaint.getFontMetrics(catFm);
        wTitle = new TextPaint(titlePaint);
        wSub = new TextPaint(subPaint);
        wPill = new Paint(pillPaint);

        posAnim.addUpdateListener(an -> applyPos(an.getAnimatedFraction()));
        posAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(Animator an) { posCanceled = true; }
            @Override public void onAnimationEnd(Animator an) { if (!posCanceled) onPosAnimEnd(); }
        });
        vertAnim.addUpdateListener(an -> applyVert(an.getAnimatedFraction()));
        vertAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(Animator an) { vertCanceled = true; }
            @Override public void onAnimationEnd(Animator an) { if (!vertCanceled) onVertEnd(); }
        });
        playAnim.setDuration(PLAY_MS);
        playAnim.setInterpolator(Ease.DECEL2);
        playAnim.addUpdateListener(an -> {
            float f = an.getAnimatedFraction();
            playScale = f >= 1f ? playTo : Ease.lerp(playFrom, playTo, f);
            invalidate();
        });

        setClickable(true);
        setLongClickable(true);
    }

    // ---------------------------------------------------------------- public API

    /** Sets the data source and shows its current track with no animation. */
    public void setSource(Source s) {
        source = s;
        for (Slot x : slots) x.reset();
        outgoingValid = false;
        cancelPos();
        removeCallbacks(catTimeout);
        catState = CAT_NONE;
        curIndex = 0;
        pos = 0f;
        notifyChanged();
    }

    /** Sets the listener for user actions. */
    public void setListener(Listener l) { listener = l; }

    /** Reserves space on the right of the cover for the lyrics/menu buttons so text stops before them (px, default 18 dp). */
    public void setOverlayEndInset(float px) {
        endInset = px;
        for (Slot s : slots) if (s.bound) ellipsize(s);
        invalidate();
    }

    /** The list or current index changed; show it with no animation (also finishes a pending category change). */
    public void notifyChanged() {
        count = source == null ? 0 : Math.max(0, source.count());
        int c = count == 0 ? 0 : clampIndex(source.current());
        if (catState == CAT_NONE) catTextSide = 0; // keep the pill text during a category change
        refreshSlots();
        if (catState == CAT_OUT || catState == CAT_WAIT) {
            catReady = true;
            curIndex = c;
            pos = c;
            ensureSlots();
            if (catState == CAT_WAIT) startCatIn(catDir);
            reportOffset();
            invalidate();
            return;
        }
        if (catState == CAT_IN) {
            curIndex = c;
            pos = c;
        } else if (dragMode == DRAG_H) {
            pos = c + (pos - curIndex); // keep the offset under the finger
            curIndex = c;
        } else if (!(posAnim.isStarted() && posMode == MODE_PAGE && posTo == c && curIndex == c)) {
            cancelPos();
            curIndex = c;
            pos = c;
        }
        onPosChanged();
    }

    /** Moves to track index (550 ms, PAGER_JUMP); more than 2 pages away jumps with no animation. */
    public void animateToIndex(int index) {
        if (count == 0) return;
        int i = clampIndex(index);
        if (catState != CAT_NONE) finishCategoryNow();
        if (dragMode == DRAG_H) {
            pos = i + (pos - curIndex);
            curIndex = i;
            onPosChanged();
            return;
        }
        curIndex = i;
        if (Math.abs(i - pos) > 2f || Math.abs(i - pos) < 1e-4f) {
            cancelPos();
            pos = i;
            onPosChanged();
        } else {
            startPos(MODE_PAGE, pos, i, JUMP_MS, Ease.PAGER_JUMP);
        }
    }

    /** Shows or hides the lyrics and menu buttons on the cover (hidden when there is no track). */
    public void setButtonsVisible(boolean on) {
        if (buttonsOn == on) return;
        buttonsOn = on;
        invalidate();
    }

    /** Full-strength lyrics button when the current track has lyrics; dimmed otherwise. */
    public void setLyricsAvailable(boolean has) {
        if (lyricsDot == has) return;
        lyricsDot = has;
        invalidate();
    }

    /** Fades the text pills and buttons (1 = shown); used while the cover flies to the mini player. */
    public void setOverlayFade(float f) {
        f = Ease.clamp(f, 0f, 1f);
        if (f == overlayFade) return;
        overlayFade = f;
        invalidate();
    }

    /** Paused = 0.975 scale, playing = 1.0; animate uses 320 ms DECEL2. */
    public void setPlaying(boolean playing, boolean animate) {
        if (playing != marqueeOn) {
            marqueeOn = playing;
            marqueeStart = AnimationUtils.currentAnimationTimeMillis();
            invalidate();
        }
        float target = playing ? 1f : PAUSED_SCALE;
        playAnim.cancel();
        if (!animate || !isAttachedToWindow()) {
            playScale = target;
            invalidate();
            return;
        }
        if (playScale == target) return;
        playFrom = playScale;
        playTo = target;
        playAnim.start();
    }

    /** Writes the current cover image rect (with play scale and rubber offset) in view coordinates. */
    public void getCoverRect(RectF out) {
        float cx = sqL + size * 0.5f, cy = sqT + size * 0.5f + rubber;
        float half = (size * 0.5f - inset) * playScale;
        out.set(cx - half, cy - half, cx + half, cy + half);
    }

    // ---------------------------------------------------------------- layout

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) w = Ui.dpi(360);
        int padW = getPaddingLeft() + getPaddingRight(), padH = getPaddingTop() + getPaddingBottom();
        int square = w - padW + padH;
        int h = MeasureSpec.getSize(hSpec);
        int hm = MeasureSpec.getMode(hSpec);
        if (hm == MeasureSpec.AT_MOST) h = Math.min(h, square);
        else if (hm == MeasureSpec.UNSPECIFIED) h = square;
        setMeasuredDimension(w, h);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float aw = w - getPaddingLeft() - getPaddingRight();
        float ah = h - getPaddingTop() - getPaddingBottom();
        size = Math.max(0f, Math.min(aw, ah));
        sqL = getPaddingLeft() + (aw - size) * 0.5f;
        sqT = getPaddingTop() + (ah - size) * 0.5f;
        page = CoverMath.PAGE * size;
        // Whole pixels, so the ready-made art lands 1:1 on screen pixels (crisp) when the cover is still.
        float il = Math.round(sqL + inset), it = Math.round(sqT + inset), is = Math.max(0, Math.round(size - 2f * inset));
        imgRect.set(il, it, il + is, it + is);
        prepSize = (int) is;
        layoutStamp++;
        float bs = btnSize * btnScale, br = sqL + size - textMargin, bb = sqT + size - textMargin;
        btnRects[BTN_MENU].set(br - bs, bb - bs, br, bb);
        btnRects[BTN_LYRICS].setEmpty(); // minimal: lyrics open by swipe-up or from the menu
        for (int i = 0; i < 2; i++) {
            RectF r = btnRects[i];
            if (r.isEmpty()) continue;
            int half = Math.round(btnIcon * btnScale / 2f);
            int ix = Math.round(r.centerX()), iy = Math.round(r.centerY());
            btnIcons[i].setBounds(ix - half, iy - half, ix + half, iy + half);
        }
        buildShadow();
        notePaint.setTextSize(Math.max(1f, imgRect.width() * 0.3f));
        notePaint.getFontMetrics(noteFm);
        requestPlaceholder();
        for (Slot s : slots) {
            if (!s.bound) continue;
            ellipsize(s);
            s.updateShaders(imgRect);
            s.prep = s.oldPrep = null;
            requestPrep(s, s.gen, s.bmp);
        }
        if (outgoingValid) {
            outgoing.updateShaders(imgRect);
            outgoing.prep = outgoing.oldPrep = outgoing.ovl = null;
        }
        catTextSide = 0;
        ensureSlots();
        updateCategoryText();
        invalidate();
    }

    private void buildShadow() {
        shadowBmp = null;
        if (imgRect.width() <= 0f) return;
        float blur = Math.max(1f, shadowBlur * SHADOW_SCALE);
        int pad = (int) Math.ceil(blur * 2f);
        int bw = Math.max(1, Math.round(imgRect.width() * SHADOW_SCALE));
        int bh = Math.max(1, Math.round(imgRect.height() * SHADOW_SCALE));
        Bitmap b = Bitmap.createBitmap(bw + 2 * pad, bh + 2 * pad, Bitmap.Config.ALPHA_8);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
        float r = radius * SHADOW_SCALE;
        c.drawRoundRect(pad, pad, pad + bw, pad + bh, r, r, p);
        shadowBmp = b;
        shadowPad = pad / SHADOW_SCALE;
    }

    // ---------------------------------------------------------------- slots and art

    /** One track's cover: texts, art and its cross-fade state. */
    private static final class Slot {
        int index = -1, gen;
        boolean bound;
        String title = "", subtitle = "", titleText = "", subText = "", titleFull = "";
        float titleW, subW, titleFullW;
        Bitmap bmp, oldBmp;
        Bitmap prep, oldPrep; // ready-made rounded copies of bmp / oldBmp at display size (null until made)
        Bitmap ovl;           // ready-made title/artist pills (null until made)
        float ovlL, ovlT;
        int ovlReq;
        boolean known; // art result received (bmp may be null = placeholder)
        long fadeStart, fadeMs;
        boolean fadeWhole;
        long used;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint oldPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Matrix m = new Matrix();

        void reset() {
            index = -1;
            gen++;
            bound = false;
            title = subtitle = titleText = subText = "";
            clearArt();
        }

        void clearArt() {
            bmp = oldBmp = null;
            prep = oldPrep = null;
            paint.setShader(null);
            oldPaint.setShader(null);
            known = false;
            fadeMs = 0;
        }

        void setArt(Bitmap b, RectF dst) {
            bmp = b;
            if (b == null) { paint.setShader(null); return; }
            BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            centreCrop(m, b, dst);
            sh.setLocalMatrix(m);
            paint.setShader(sh);
        }

        void updateShaders(RectF dst) {
            if (bmp != null && paint.getShader() != null) { centreCrop(m, bmp, dst); paint.getShader().setLocalMatrix(m); }
            if (oldBmp != null && oldPaint.getShader() != null) { centreCrop(m, oldBmp, dst); oldPaint.getShader().setLocalMatrix(m); }
        }

        void copyFrom(Slot o) {
            index = -2;
            title = o.title; subtitle = o.subtitle; titleText = o.titleText; subText = o.subText;
            titleW = o.titleW; subW = o.subW; titleFull = o.titleFull; titleFullW = o.titleFullW;
            bmp = o.bmp; oldBmp = o.oldBmp; known = o.known;
            prep = o.prep; oldPrep = o.oldPrep; ovl = o.ovl; ovlL = o.ovlL; ovlT = o.ovlT; ovlReq++;
            fadeStart = o.fadeStart; fadeMs = o.fadeMs; fadeWhole = o.fadeWhole;
            paint.setShader(o.paint.getShader());
            oldPaint.setShader(o.oldPaint.getShader());
        }

        static void centreCrop(Matrix out, Bitmap b, RectF dst) {
            float bw = Math.max(1, b.getWidth()), bh = Math.max(1, b.getHeight());
            float s = Math.max(dst.width() / bw, dst.height() / bh);
            out.setScale(s, s);
            out.postTranslate(dst.left + (dst.width() - bw * s) * 0.5f, dst.top + (dst.height() - bh * s) * 0.5f);
        }
    }

    private Slot findSlot(int i) {
        for (Slot s : slots) if (s.index == i) return s;
        return null;
    }

    /** Makes sure tracks floor(pos)-1 .. floor(pos)+2 have slots (binds and loads art outside onDraw). */
    private void ensureSlots() {
        if (source == null || count == 0 || size <= 0f) return;
        int base = (int) Math.floor(pos);
        int lo = Math.max(0, base - 1), hi = Math.min(count - 1, base + 2);
        useClock++;
        for (int i = lo; i <= hi; i++) {
            Slot s = findSlot(i);
            if (s == null) {
                String t = nn(source.title(i)), st = nn(source.subtitle(i));
                for (Slot x : slots) {
                    if (x.index == -1 && x.bound && x.title.equals(t) && x.subtitle.equals(st)) { s = x; break; }
                }
                if (s != null) {
                    s.index = i; // same track moved in the list: keep its art
                } else {
                    s = pickFree(lo, hi);
                    bind(s, i, t, st);
                }
            }
            s.used = useClock;
        }
    }

    private Slot pickFree(int lo, int hi) {
        Slot best = null;
        for (Slot s : slots) {
            if (s.index >= lo && s.index <= hi) continue;
            if (best == null) { best = s; continue; }
            boolean sFree = s.index < 0, bFree = best.index < 0;
            if (sFree != bFree ? sFree : s.used < best.used) best = s;
        }
        return best;
    }

    private void bind(Slot s, int i, String t, String st) {
        s.index = i;
        s.gen++;
        s.bound = true;
        s.clearArt();
        s.title = t;
        s.subtitle = st;
        ellipsize(s);
        final Slot slot = s;
        final int gen = s.gen;
        bindingSlot = s;
        try {
            source.loadArt(i, Math.max(1, Math.round(imgRect.width())), b -> deliverArt(slot, gen, b));
        } finally {
            bindingSlot = null;
        }
    }

    private void deliverArt(Slot s, int gen, Bitmap b) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> deliverArt(s, gen, b));
            return;
        }
        if (s.gen != gen) return;
        if (s.known && b == s.bmp) return;
        boolean sync = bindingSlot == s;
        if (sync) {
            s.fadeMs = 0;
            s.oldBmp = null;
            s.oldPrep = null;
            s.oldPaint.setShader(null);
        } else if (s.known) {
            // Hi-res (or later) art replaces what is shown: cross-fade 300 ms.
            s.oldBmp = s.bmp;
            s.oldPrep = s.prep;
            s.oldPaint.setShader(s.paint.getShader());
            s.fadeWhole = false;
            s.fadeMs = HIRES_FADE_MS;
            s.fadeStart = AnimationUtils.currentAnimationTimeMillis();
        } else {
            // Late art with nothing shown before: the whole cover fades in over 200 ms.
            s.fadeWhole = true;
            s.fadeMs = ART_FADE_MS;
            s.fadeStart = AnimationUtils.currentAnimationTimeMillis();
        }
        s.setArt(b, imgRect);
        s.prep = null;
        s.known = true;
        requestPrep(s, gen, b);
        invalidate();
    }

    // ---------------------------------------------------------------- ready-made bitmaps (PREP thread)

    /** Makes the rounded display-size copy of art b for slot s in the background. */
    private void requestPrep(Slot s, int gen, Bitmap b) {
        if (b == null || prepSize <= 0) return;
        final int px = prepSize, stamp = layoutStamp;
        final float r = radius;
        PREP.execute(() -> {
            Bitmap out = roundedArt(b, px, r);
            if (out == null) return;
            main.post(() -> {
                if (s.gen != gen || stamp != layoutStamp) return;
                if (s.bmp == b) s.prep = out;
                else if (s.oldBmp == b) s.oldPrep = out;
                else return;
                invalidate();  // same look; also lets warmUp run
            });
        });
    }

    private static Bitmap roundedArt(Bitmap b, int px, float r) {
        try {
            if (b.isRecycled()) return null;
            Bitmap src = b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
            if (src == null) return null;
            Bitmap out = Bitmap.createBitmap(px + 2 * PREP_PAD, px + 2 * PREP_PAD, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            RectF dst = new RectF(PREP_PAD, PREP_PAD, PREP_PAD + px, PREP_PAD + px);
            BitmapShader sh = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            Slot.centreCrop(m, src, dst);
            sh.setLocalMatrix(m);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setShader(sh);
            cv.drawRoundRect(dst, r, r, p);
            return toGpu(out);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** Copies to GPU memory on this thread (no upload later on the render thread); falls back to a prepared plain bitmap. */
    private static Bitmap toGpu(Bitmap b) {
        Bitmap hw = null;
        try { hw = b.copy(Bitmap.Config.HARDWARE, false); } catch (RuntimeException ignored) { }
        if (hw != null) { b.recycle(); return hw; }
        b.prepareToDraw();
        return b;
    }

    private void requestPlaceholder() {
        placeholderPrep = null;
        if (prepSize <= 0) return;
        final int px = prepSize, stamp = layoutStamp;
        final float r = radius;
        final Paint bg = new Paint(placeholderPaint);
        final TextPaint note = new TextPaint(notePaint);
        bg.setAlpha(255);
        note.setAlpha(255);
        note.setTextSize(Math.max(1f, px * 0.3f));
        PREP.execute(() -> {
            Bitmap out;
            try {
                out = Bitmap.createBitmap(px + 2 * PREP_PAD, px + 2 * PREP_PAD, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                cv.drawRoundRect(PREP_PAD, PREP_PAD, PREP_PAD + px, PREP_PAD + px, r, r, bg);
                Paint.FontMetrics fm = note.getFontMetrics();
                cv.drawText(NOTE, PREP_PAD + px * 0.5f, PREP_PAD + px * 0.5f - (fm.ascent + fm.descent) * 0.5f, note);
                out = toGpu(out);
            } catch (RuntimeException | OutOfMemoryError e) {
                return;
            }
            final Bitmap o = out;
            main.post(() -> { if (stamp == layoutStamp) placeholderPrep = o; });
        });
    }

    /** Makes the ready-made title/artist pills for slot s (as drawOverlay draws them at full alpha, not scrolling). */
    private void requestOverlay(Slot s) {
        s.ovl = null;
        final int req = ++s.ovlReq;
        if (size <= 0f || (s.titleText.isEmpty() && s.subText.isEmpty())) return;
        final String title = s.titleText, sub = s.subText;
        final float titleW = s.titleW, subW = s.subW;
        final float left = sqL + textMargin, bottom = sqT + size - textMargin;
        final float hT = title.isEmpty() ? 0f : titleFm.bottom - titleFm.top + 2f * pillPadV;
        final float hS = sub.isEmpty() ? 0f : subFm.bottom - subFm.top + 2f * pillPadV;
        final float h = hT + hS + (hT > 0f && hS > 0f ? lineGap : 0f);
        final float w = Math.max(title.isEmpty() ? 0f : titleW, sub.isEmpty() ? 0f : subW) + 2f * pillPadH;
        final float top = bottom - h;
        final float oL = (float) Math.floor(left) - PREP_PAD, oT = (float) Math.floor(top) - PREP_PAD;
        final int bw = (int) Math.ceil(left + w - oL) + PREP_PAD, bh = (int) Math.ceil(bottom - oT) + PREP_PAD;
        final float tTop = titleFm.top, sTop = subFm.top;
        PREP.execute(() -> {
            Bitmap out;
            try {
                out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                cv.translate(-oL, -oT);
                float b = bottom;
                if (!sub.isEmpty()) {
                    float t = b - hS;
                    cv.drawRoundRect(left, t, left + subW + 2f * pillPadH, b, pillRadius, pillRadius, wPill);
                    cv.drawText(sub, left + pillPadH, t + pillPadV - sTop, wSub);
                    b = t - lineGap;
                }
                if (!title.isEmpty()) {
                    float t = b - hT;
                    cv.drawRoundRect(left, t, left + titleW + 2f * pillPadH, b, pillRadius, pillRadius, wPill);
                    cv.drawText(title, left + pillPadH, t + pillPadV - tTop, wTitle);
                }
                out = toGpu(out);
            } catch (RuntimeException | OutOfMemoryError e) {
                return;
            }
            final Bitmap o = out;
            main.post(() -> {
                if (s.ovlReq != req) return;
                s.ovl = o;
                s.ovlL = oL;
                s.ovlT = oT;
                if (!warmed) invalidate();
            });
        });
    }

    /** After notifyChanged: keep slots whose track still sits at the same index, park the rest for reuse. */
    private void refreshSlots() {
        for (Slot s : slots) {
            if (s.index < 0) continue;
            if (s.index >= count || source == null) { s.index = -1; continue; }
            if (!s.title.equals(nn(source.title(s.index))) || !s.subtitle.equals(nn(source.subtitle(s.index)))) s.index = -1;
        }
    }

    private void ellipsize(Slot s) {
        float max = Math.max(0f, size - textMargin - endInset - 2f * pillPadH);
        s.titleFull = s.title;
        s.titleFullW = titlePaint.measureText(s.title);
        s.titleText = TextUtils.ellipsize(s.title, titlePaint, max, TextUtils.TruncateAt.END).toString();
        s.subText = TextUtils.ellipsize(s.subtitle, subPaint, max, TextUtils.TruncateAt.END).toString();
        s.titleW = titlePaint.measureText(s.titleText);
        s.subW = subPaint.measureText(s.subText);
        requestOverlay(s);
    }

    private static String nn(String s) { return s == null ? "" : s; }

    private int clampIndex(int i) { return Math.max(0, Math.min(count - 1, i)); }

    // ---------------------------------------------------------------- drawing

    @Override protected void onDraw(Canvas c) {
        if (size <= 0f) return;
        long now = AnimationUtils.currentAnimationTimeMillis();
        boolean more = false;
        if (catState != CAT_NONE) {
            Slot s = catState == CAT_IN ? findSlot(curIndex) : (outgoingValid ? outgoing : null);
            if (s != null) more = drawCover(c, s, catP, now);
            if (catState != CAT_IN) {
                float a = Math.abs(catP);
                drawCategoryPill(c, catDir, a, Ease.clamp((1f - a) / 0.4f, 0f, 1f));
            }
        } else if (count > 0) {
            int n = 0, base = (int) Math.floor(pos);
            for (int i = base - 1; i <= base + 2; i++) {
                if (i < 0 || i >= count || CoverMath.coverAlpha(i - pos) <= 0f) continue;
                drawIdx[n++] = i;
            }
            for (int a = 1; a < n; a++) { // farthest first
                int v = drawIdx[a];
                float dv = Math.abs(v - pos);
                int b = a - 1;
                while (b >= 0 && Math.abs(drawIdx[b] - pos) < dv) { drawIdx[b + 1] = drawIdx[b]; b--; }
                drawIdx[b + 1] = v;
            }
            for (int k = 0; k < n; k++) {
                Slot s = findSlot(drawIdx[k]);
                if (s != null && drawCover(c, s, drawIdx[k] - pos, now)) more = true;
            }
            float hi = count - 1;
            if (pos > hi) drawCategoryPill(c, 1, pos - hi, 1f);
            else if (pos < 0f) drawCategoryPill(c, -1, -pos, 1f);
        }
        if (!warmed) warmUp(c);
        if (more) postInvalidateOnAnimation();
    }

    /**
     * Once per process, as soon as ready-made bitmaps exist: draws a tilted cover at alpha 1/255 (not
     * visible), so the GPU programs for tilted, faded bitmaps are built now and not on the first swipe.
     */
    private void warmUp(Canvas c) {
        Slot s = findSlot(curIndex);
        if (s == null || s.prep == null || s.ovl == null || shadowBmp == null) return;
        warmed = true;
        float cx = sqL + size * 0.5f, cy = sqT + size * 0.5f;
        camera.save();
        camera.rotateX(CoverMath.rotationX(0.5f));
        camera.rotateY(CoverMath.rotationY(0.5f));
        camera.getMatrix(matrix);
        camera.restore();
        matrix.preTranslate(-cx, -cy);
        matrix.postTranslate(cx, cy);
        int sv = c.save();
        c.concat(matrix);
        shadowPaint.setAlpha(1);
        c.drawBitmap(shadowBmp, null, imgRect, shadowPaint);
        prepPaint.setAlpha(1);
        c.drawBitmap(s.prep, imgRect.left - PREP_PAD, imgRect.top - PREP_PAD, prepPaint);
        c.drawBitmap(s.ovl, s.ovlL, s.ovlT, prepPaint);
        c.restoreToCount(sv);
    }

    /** Draws one cover at page offset p; returns true while its art is still fading. */
    private boolean drawCover(Canvas c, Slot s, float p, long now) {
        float alpha = CoverMath.coverAlpha(p);
        if (alpha <= 0f) return false;
        float ap = Math.abs(p);
        float scale = CoverMath.coverScale(p) * playScale;
        float cx = sqL + size * 0.5f, cy = sqT + size * 0.5f;
        float tx = p * page;
        if (ap < 1e-4f) {
            matrix.setScale(scale, scale, cx, cy);
            matrix.postTranslate(tx, rubber);
        } else {
            camera.save();
            camera.rotateX(CoverMath.rotationX(p));
            camera.rotateY(CoverMath.rotationY(p));
            camera.getMatrix(matrix);
            camera.restore();
            matrix.preTranslate(-cx, -cy);
            matrix.postTranslate(cx + tx, cy + rubber);
            matrix.preScale(scale, scale, cx, cy);
        }
        c.save();
        c.concat(matrix);

        boolean fading = false;
        if (s.known) {
            float f = 1f;
            if (s.fadeMs > 0) {
                f = (now - s.fadeStart) / (float) s.fadeMs;
                if (f >= 1f) {
                    f = 1f;
                    s.fadeMs = 0;
                    s.oldBmp = null;
                    s.oldPrep = null;
                    s.oldPaint.setShader(null);
                } else {
                    if (f < 0f) f = 0f;
                    fading = true;
                }
            }
            float whole = s.fadeMs > 0 && s.fadeWhole ? f : 1f;
            if (shadowBmp != null) {
                shadowPaint.setAlpha((int) (255f * SHADOW_ALPHA * alpha * alpha * whole));
                tmp.set(imgRect.left - shadowPad, imgRect.top - shadowPad + shadowDy,
                        imgRect.right + shadowPad, imgRect.bottom + shadowPad + shadowDy);
                c.drawBitmap(shadowBmp, null, tmp, shadowPaint);
            }
            if (s.fadeMs > 0 && !s.fadeWhole) drawArt(c, s.oldBmp, s.oldPrep, s.oldPaint, (int) (255f * alpha));
            drawArt(c, s.bmp, s.prep, s.paint, (int) (255f * alpha * f));
        }

        float oa = alpha * CoverMath.overlayAlpha(p) * overlayFade;
        if (oa > 0.004f && drawOverlay(c, s, oa, ap < 1e-4f)) fading = true;
        c.restore();
        return fading;
    }

    private void drawArt(Canvas c, Bitmap bmp, Bitmap prep, Paint p, int alpha) {
        if (alpha <= 0) return;
        if (bmp != null && !bmp.isRecycled()) {
            if (prep != null) {
                prepPaint.setAlpha(alpha);
                c.drawBitmap(prep, imgRect.left - PREP_PAD, imgRect.top - PREP_PAD, prepPaint);
                return;
            }
            if (p.getShader() != null) {
                p.setAlpha(alpha);
                c.drawRoundRect(imgRect, radius, radius, p);
                return;
            }
        }
        if (placeholderPrep != null) {
            prepPaint.setAlpha(alpha);
            c.drawBitmap(placeholderPrep, imgRect.left - PREP_PAD, imgRect.top - PREP_PAD, prepPaint);
            return;
        }
        placeholderPaint.setAlpha(alpha);
        c.drawRoundRect(imgRect, radius, radius, placeholderPaint);
        notePaint.setAlpha(alpha);
        c.drawText(NOTE, imgRect.centerX(), imgRect.centerY() - (noteFm.ascent + noteFm.descent) * 0.5f, notePaint);
    }

    /** Title and subtitle pills, bottom-left of the cover square (spec 1.3); returns true while the title scrolls. */
    private boolean drawOverlay(Canvas c, Slot s, float oa, boolean centred) {
        if (!centred && s.ovl != null) { // tilted: the ready-made pills (vector text would be slow here)
            prepPaint.setAlpha((int) (255f * oa));
            c.drawBitmap(s.ovl, s.ovlL, s.ovlT, prepPaint);
            return false;
        }
        boolean more = false;
        float left = sqL + textMargin;
        float bottom = sqT + size - textMargin;
        int pillA = (int) (alphaOf(Ui.TEXT_PILL) * oa);
        int textA = (int) (255f * oa);
        if (!s.subText.isEmpty()) {
            float h = subFm.bottom - subFm.top + 2f * pillPadV;
            float top = bottom - h;
            pillPaint.setAlpha(pillA);
            c.drawRoundRect(left, top, left + s.subW + 2f * pillPadH, bottom, pillRadius, pillRadius, pillPaint);
            subPaint.setAlpha(textA);
            c.drawText(s.subText, left + pillPadH, top + pillPadV - subFm.top, subPaint);
            bottom = top - lineGap;
        }
        if (!s.titleText.isEmpty()) {
            float h = titleFm.bottom - titleFm.top + 2f * pillPadV;
            float top = bottom - h;
            float maxW = Math.max(0f, size - textMargin - endInset - 2f * pillPadH);
            boolean scroll = centred && marqueeOn && s.titleFullW > maxW + 1f && dragMode == DRAG_NONE && rubber == 0f;
            pillPaint.setAlpha(pillA);
            titlePaint.setAlpha(textA);
            if (!scroll) {
                c.drawRoundRect(left, top, left + s.titleW + 2f * pillPadH, bottom, pillRadius, pillRadius, pillPaint);
                c.drawText(s.titleText, left + pillPadH, top + pillPadV - titleFm.top, titlePaint);
            } else {
                // Marquee: pause, scroll the whole title plus a gap, repeat.
                float gap = Ui.dp(40f), loop = s.titleFullW + gap;
                long scrollMs = (long) (loop / Ui.dp(MARQUEE_DP_S) * 1000f);
                long t = (AnimationUtils.currentAnimationTimeMillis() - marqueeStart) % (MARQUEE_PAUSE_MS + scrollMs);
                float off = t < MARQUEE_PAUSE_MS ? 0f : (t - MARQUEE_PAUSE_MS) / (float) scrollMs * loop;
                c.drawRoundRect(left, top, left + maxW + 2f * pillPadH, bottom, pillRadius, pillRadius, pillPaint);
                int sv = c.save();
                c.clipRect(left + pillPadH * 0.5f, top, left + maxW + pillPadH * 1.5f, bottom);
                float base = top + pillPadV - titleFm.top;
                c.drawText(s.titleFull, left + pillPadH - off, base, titlePaint);
                if (off > 0f) c.drawText(s.titleFull, left + pillPadH - off + loop, base, titlePaint);
                c.restoreToCount(sv);
                more = true;
            }
        }
        if (buttonsOn && centred) drawButtons(c, oa);
        return more;
    }

    private void drawButtons(Canvas c, float oa) {
        for (int i = 0; i < 2; i++) {
            RectF r = btnRects[i];
            if (r.isEmpty()) continue;
            float rr = r.height() / 2f;
            boolean down = btnDown == i;
            float ia = i == BTN_LYRICS && !lyricsDot ? 0.4f : 1f; // no lyrics found: quieter button
            btnPaint.setColor(down ? 0xE0303030 : Ui.TEXT_PILL);
            btnPaint.setAlpha((int) ((down ? 0xE0 : alphaOf(Ui.TEXT_PILL)) * oa));
            if (down) {
                int sv = c.save();
                c.scale(0.92f, 0.92f, r.centerX(), r.centerY());
                c.drawRoundRect(r, rr, rr, btnPaint);
                btnIcons[i].setAlpha((int) (255f * oa * ia));
                btnIcons[i].draw(c);
                c.restoreToCount(sv);
            } else {
                c.drawRoundRect(r, rr, rr, btnPaint);
                btnIcons[i].setAlpha((int) (255f * oa * ia));
                btnIcons[i].draw(c);
            }
        }
    }

    private int buttonAt(float x, float y) {
        if (!buttonsOn || count == 0 || overlayFade < 0.5f) return BTN_NONE;
        float slack = Ui.dp(4f);
        for (int i = 0; i < 2; i++) {
            RectF r = btnRects[i];
            if (r.isEmpty()) continue;
            if (x >= r.left - slack && x <= r.right + slack && y >= r.top - slack && y <= r.bottom + slack) return i;
        }
        return BTN_NONE;
    }

    private static int alphaOf(int color) { return color >>> 24; }

    /** Category pill in the gap past the list end (spec 2.2). */
    private void drawCategoryPill(Canvas c, int dir, float over, float fade) {
        if (dir != catTextSide || catText.isEmpty()) return;
        float a = Ease.clamp(over / 0.3f, 0f, 1f) * fade;
        if (a <= 0.004f) return;
        float halfImg = imgRect.width() * 0.5f * CoverMath.coverScale(over) * playScale;
        float cx = sqL + size * 0.5f, cy = sqT + size * 0.5f + rubber;
        float w = getWidth();
        float pw = catTextW + 2f * catPadH, ph = catFm.bottom - catFm.top + 2f * catPadV;
        float gc;
        if (dir > 0) gc = ((cx - over * page + halfImg) + w) * 0.5f;
        else gc = (cx + over * page - halfImg) * 0.5f;
        float lo = pw * 0.5f + catEdge, hi = w - pw * 0.5f - catEdge;
        gc = lo > hi ? w * 0.5f : Ease.clamp(gc, lo, hi);
        tmp.set(gc - pw * 0.5f, cy - ph * 0.5f, gc + pw * 0.5f, cy + ph * 0.5f);
        catPillPaint.setAlpha((int) (255f * a));
        c.drawRoundRect(tmp, pillRadius, pillRadius, catPillPaint);
        catPaint.setAlpha((int) (255f * a));
        c.drawText(catText, tmp.left + catPadH, tmp.top + catPadV - catFm.top, catPaint);
    }

    // ---------------------------------------------------------------- page position

    private void onPosChanged() {
        ensureSlots();
        updateCategoryText();
        reportOffset();
        invalidate();
    }

    private void reportOffset() {
        float off = (catState != CAT_NONE || count == 0) ? 0f : pos - curIndex;
        if (off == lastOffset) return;
        lastOffset = off;
        if (listener != null) listener.onPageOffset(off);
    }

    private void updateCategoryText() {
        if (source == null || count == 0 || getWidth() == 0) return;
        int side = pos > count - 1 ? 1 : pos < 0f ? -1 : 0;
        if (side == 0 || side == catTextSide) return;
        catTextSide = side;
        String name = source.categoryName(side);
        String t = name != null ? name : side > 0 ? "No next category" : "No previous category";
        float max = Math.max(0f, getWidth() * 0.6f - 2f * catPadH);
        catText = TextUtils.ellipsize(t, catPaint, max, TextUtils.TruncateAt.END).toString();
        catTextW = catPaint.measureText(catText);
    }

    private void dragBy(float d) {
        float hi = count - 1;
        if (d > 0f && pos >= hi) d *= CoverMath.resistance((pos - hi) * page, size);
        else if (d < 0f && pos <= 0f) d *= CoverMath.resistance(-pos * page, size);
        pos += d;
        onPosChanged();
    }

    private void releaseHorizontal(float vx) {
        if (count == 0) return;
        float hi = count - 1;
        if (pos > hi || pos < 0f) {
            int dir = pos > hi ? 1 : -1;
            float over = dir > 0 ? pos - hi : -pos;
            if (CoverMath.categoryCommit(over) && source != null && source.categoryName(dir) != null) {
                startCategory(dir, over, vx);
                return;
            }
            settleTo(dir > 0 ? count - 1 : 0, vx);
            return;
        }
        int target = clampIndex(curIndex + CoverMath.releaseStep(pos - curIndex, -vx));
        int dir = target > curIndex ? 1 : -1;
        boolean changed = target != curIndex;
        curIndex = target;
        settleTo(target, vx);
        if (changed && listener != null) listener.onTrackSelected(target, dir);
        reportOffset();
    }

    private void settleTo(int target, float vx) {
        startPos(MODE_PAGE, pos, target, CoverMath.settleMs((target - pos) * page, -vx), Ease.OUT_CUBIC);
    }

    private void startPos(int mode, float from, float to, long ms, TimeInterpolator interp) {
        cancelPos();
        posMode = mode;
        posFrom = from;
        posTo = to;
        if (ms <= 0) {
            onPosAnimEnd();
            return;
        }
        posCanceled = false;
        posAnim.setDuration(ms);
        posAnim.setInterpolator(interp);
        posAnim.start();
    }

    private void cancelPos() {
        if (posAnim.isStarted()) {
            posCanceled = true;
            posAnim.cancel();
        }
    }

    private void applyPos(float f) {
        float v = f >= 1f ? posTo : posFrom + (posTo - posFrom) * f;
        if (posMode == MODE_PAGE) {
            pos = v;
            onPosChanged();
        } else {
            catP = v;
            invalidate();
        }
    }

    private void onPosAnimEnd() {
        applyPos(1f);
        if (posMode == MODE_PAGE) {
            if (listener != null) listener.onSettled();
        } else if (posMode == MODE_CAT_OUT) {
            if (catReady) {
                startCatIn(catDir);
            } else {
                catState = CAT_WAIT;
                removeCallbacks(catTimeout);
                postDelayed(catTimeout, CAT_WAIT_MS);
            }
        } else if (posMode == MODE_CAT_IN) {
            catState = CAT_NONE;
            catTextSide = 0;
            catP = 0f;
            pos = curIndex;
            onPosChanged();
        }
    }

    // ---------------------------------------------------------------- category change

    private void startCategory(int dir, float over, float vx) {
        Slot s = findSlot(curIndex);
        outgoingValid = s != null;
        if (s != null) outgoing.copyFrom(s);
        catDir = dir;
        catReady = false;
        catState = CAT_OUT;
        float from = -dir * over, to = -dir;
        pos = curIndex;
        reportOffset();
        startPos(MODE_CAT_OUT, from, to, CoverMath.settleMs((to - from) * page, vx), Ease.OUT_CUBIC);
        if (listener != null) listener.onCategory(dir);
    }

    /** New (or unchanged, after a timeout) current cover slides in from page offset fromP. */
    private void startCatIn(float fromP) {
        removeCallbacks(catTimeout);
        catState = CAT_IN;
        outgoingValid = false;
        ensureSlots();
        startPos(MODE_CAT_IN, fromP, 0f, CAT_IN_MS, Ease.OUT_CUBIC);
    }

    private void finishCategoryNow() {
        cancelPos();
        removeCallbacks(catTimeout);
        catState = CAT_NONE;
        catTextSide = 0;
        catP = 0f;
        outgoingValid = false;
        pos = curIndex;
        onPosChanged();
    }

    // ---------------------------------------------------------------- vertical

    private void setVerticalDrag(float dy) {
        float d = size > 0f ? dy / size : 0f;
        boolean target = d > 0f || (d < 0f && upTarget);
        if (d == 0f) {
            vertProgress = 0f;
            rubber = 0f;
        } else if (target) {
            vertProgress = Ease.clamp(d, -1f, 1f);
            rubber = 0f;
        } else {
            vertProgress = 0f;
            rubber = CoverMath.rubberBand(d) * size;
        }
        reportVertical();
        invalidate();
    }

    private void releaseVertical(float vy) {
        if (rubber != 0f) {
            startVert(V_RUBBER, rubber, 0f, CoverMath.rubberReturnMs(rubber / size), Ease.OUT_CUBIC);
            return;
        }
        int c = CoverMath.verticalCommit(vertProgress, vy / Ui.density, true, upTarget);
        if (c != 0) {
            vertCommitting = true;
            startVert(V_PROGRESS, vertProgress, c, V_COMMIT_MS, Ease.ACCEL_DECEL);
            if (listener != null) {
                if (c > 0) listener.onSwipeDown(); else listener.onSwipeUp();
            }
        } else {
            startVert(V_PROGRESS, vertProgress, 0f, V_CANCEL_MS, Ease.ACCEL_DECEL);
        }
    }

    private void startVert(int mode, float from, float to, long ms, TimeInterpolator interp) {
        if (vertAnim.isStarted()) { vertCanceled = true; vertAnim.cancel(); }
        vertMode = mode;
        vertFrom = from;
        vertTo = to;
        if (ms <= 0 || from == to) {
            onVertEnd();
            return;
        }
        vertCanceled = false;
        vertAnim.setDuration(ms);
        vertAnim.setInterpolator(interp);
        vertAnim.start();
    }

    private void applyVert(float f) {
        float v = f >= 1f ? vertTo : vertFrom + (vertTo - vertFrom) * f;
        if (vertMode == V_RUBBER) rubber = v;
        else { vertProgress = v; reportVertical(); }
        invalidate();
    }

    private void onVertEnd() {
        applyVert(1f);
        if (vertMode == V_PROGRESS && vertCommitting) {
            // The scene has taken over; reset quietly so the next drag starts from 0.
            vertCommitting = false;
            vertProgress = 0f;
            lastVert = 0f;
        }
    }

    private void reportVertical() {
        if (vertProgress == lastVert) return;
        lastVert = vertProgress;
        if (listener != null) listener.onVerticalProgress(vertProgress);
    }

    // ---------------------------------------------------------------- touch

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (tracker == null) tracker = VelocityTracker.obtain();
        // Track velocity in screen coordinates, so moving this view during a drag does not skew it.
        float ox = e.getRawX() - e.getX(), oy = e.getRawY() - e.getY();
        e.offsetLocation(ox, oy);
        tracker.addMovement(e);
        e.offsetLocation(-ox, -oy);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                activeId = e.getPointerId(0);
                downX = lastX = e.getRawX();
                downY = lastY = e.getRawY();
                longFired = false;
                caught = false;
                dragMode = DRAG_NONE;
                if (catState != CAT_NONE) finishCategoryNow();
                if (vertAnim.isStarted()) vertAnim.end();
                if (posAnim.isStarted()) {
                    // Catch the moving cover: no tap, drag continues from here.
                    cancelPos();
                    caught = true;
                    if (count > 0) {
                        dragMode = DRAG_H;
                        disallowIntercept();
                    }
                } else {
                    btnDown = buttonAt(e.getX(), e.getY());
                    if (btnDown != BTN_NONE) invalidate();
                    else postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                int idx = e.findPointerIndex(activeId);
                if (idx < 0) return true;
                float x = e.getRawX(idx), y = e.getRawY(idx);
                if (dragMode == DRAG_NONE) {
                    float dx = x - downX, dy = y - downY;
                    if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                        removeCallbacks(longPress);
                        if (btnDown != BTN_NONE) { btnDown = BTN_NONE; invalidate(); }
                        if (longFired) {
                            dragMode = DRAG_IGNORE;
                        } else if (Math.abs(dy) > Math.abs(dx)) {
                            dragMode = DRAG_V;
                            vStartY = y;
                            upTarget = source != null && source.hasLyrics();
                        } else {
                            dragMode = count > 0 ? DRAG_H : DRAG_IGNORE;
                        }
                        disallowIntercept();
                        lastX = x;
                        lastY = y;
                    }
                } else if (dragMode == DRAG_H) {
                    float dx = x - lastX;
                    lastX = x;
                    if (page > 0f) dragBy(-dx / page);
                } else if (dragMode == DRAG_V) {
                    lastY = y;
                    setVerticalDrag(y - vStartY);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = e.getActionIndex();
                if (e.getPointerId(idx) == activeId && e.getPointerCount() > 1) {
                    int ni = idx == 0 ? 1 : 0;
                    float nx = e.getRawX(ni), ny = e.getRawY(ni);
                    vStartY += ny - lastY; // keep continuity when the finger changes
                    downX += nx - lastX;
                    downY += ny - lastY;
                    lastX = nx;
                    lastY = ny;
                    activeId = e.getPointerId(ni);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                tracker.computeCurrentVelocity(1000, maxFling);
                float vx = tracker.getXVelocity(activeId), vy = tracker.getYVelocity(activeId);
                if (dragMode == DRAG_H) releaseHorizontal(vx);
                else if (dragMode == DRAG_V) releaseVertical(vy);
                else if (dragMode == DRAG_NONE && btnDown != BTN_NONE) fireButton(btnDown);
                else if (dragMode == DRAG_NONE && !longFired && !caught) performClick();
                endTouch();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                removeCallbacks(longPress);
                if (dragMode == DRAG_H) releaseHorizontal(0f);
                else if (dragMode == DRAG_V) releaseVertical(0f);
                endTouch();
                return true;
            }
            default:
                return true;
        }
    }

    private void fireButton(int b) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener == null) return;
        if (b == BTN_LYRICS) listener.onLyricsButton(); else listener.onMenuButton();
    }

    private void endTouch() {
        if (btnDown != BTN_NONE) { btnDown = BTN_NONE; invalidate(); }
        dragMode = DRAG_NONE;
        if (tracker != null) { tracker.recycle(); tracker = null; }
    }

    private void disallowIntercept() {
        ViewParent p = getParent();
        if (p != null) p.requestDisallowInterceptTouchEvent(true);
    }

    private void fireLongPress() {
        if (dragMode != DRAG_NONE) return;
        longFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener != null) listener.onLongPress();
    }

    /** Tap: reports onTap (also used by accessibility). */
    @Override public boolean performClick() {
        super.performClick();
        if (listener != null) listener.onTap();
        return true;
    }

    /** Long click from accessibility: reports onLongPress. */
    @Override public boolean performLongClick() {
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED);
        if (listener != null) listener.onLongPress();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(longPress);
        if (catState != CAT_NONE) finishCategoryNow();
        if (posAnim.isStarted()) posAnim.end(); // lands on its page and reports onSettled
        if (vertAnim.isStarted()) vertAnim.end();
        if (playAnim.isStarted()) playAnim.end();
        endTouch();
    }
}
