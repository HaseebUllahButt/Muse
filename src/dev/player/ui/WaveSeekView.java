package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AnimationUtils;

import java.util.Arrays;

/**
 * Scrolling wave seekbar under a fixed centre cursor (spec 4, 3.3). Pure UI: data comes in through
 * setters, user seeks go out through {@link Listener}.
 */
public class WaveSeekView extends View {

    /** Seek events from the user. */
    public interface Listener {
        /** The finger went down on the wave; the seeking state starts. */
        void onSeekStart();
        /** The target time under the cursor changed while dragging. */
        void onSeekPreview(long ms);
        /** The finger lifted: seek once to this time. */
        void onSeekCommit(long ms);
        /** The touch ended without a drag (a plain tap or a vertical swipe); no seek. */
        void onSeekCancel();
    }

    private static final int N = WaveMath.BARS;
    private static final int IDLE = 0, DRAG = 1, FLING = 2, SPRING = 3;
    private static final long JUMP_MS = 150, PRESS_MS = 250, MORPH_MS = 400, MORPH_NONE_MS = 150;

    private static final int UNPLAYED = 0xA8FFFFFF;
    private static final int UNPLAYED_RIM = 0x2A000000;
    private static final int PLAYED = 0x407E7E7E;
    private static final int DISABLED = 0x805A5A5A;
    private static final int CURSOR = 0xFFFFFFFF;

    // sizes in px
    private final float barW, gap, minH, radius, cursorW, k5, k20, lenPx;
    private final int touchSlop, minFling, maxFling;

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF rimRect = new RectF();

    private Listener listener;
    private int playedColor = PLAYED;

    // player position, interpolated with the frame clock
    private long durMs, basePos, baseTime;
    private boolean playing;
    private float corr;          // shown minus player px at corrStart, eased away over 150 ms
    private long corrStart;

    // scroll state
    private int mode = IDLE;
    private float raw;           // finger-space scroll while dragging or flinging
    private float flingFrom, flingV;
    private long flingStart;
    private float flingT;
    private float springFrom, springTo;
    private long springStart, springDur;
    private float lastDrawn = Float.NaN;

    // touch
    private VelocityTracker vt;
    private int pointerId = -1;
    private float downX, downY, lastX;
    private boolean tracking, dragging, ignoring;
    private long lastPreview = Long.MIN_VALUE;

    // cursor press animation
    private float cursorFrom, cursorTo;
    private long cursorStart = Long.MIN_VALUE;

    // bar heights
    private final float[] from = new float[N], to = new float[N], data = new float[N], scratch = new float[N];
    private boolean hasData;
    private int kind = 0;        // 0 none, 1 placeholder, 2 data
    private long morphStart = Long.MIN_VALUE, morphDur = MORPH_MS;

    private boolean ticking;
    private final Runnable tick = this::onTick;

    /** Creates the view. Call Ui.init() first. */
    public WaveSeekView(Context c) {
        super(c);
        barW = Ui.dp(8);
        gap = Ui.dp(1.25f);
        minH = Ui.dp(10);
        radius = barW / 2;
        cursorW = Ui.dp(1.5f);
        k5 = Ui.dp(5);
        k20 = Ui.dp(20);
        lenPx = N * barW + (N - 1) * gap;
        ViewConfiguration vc = ViewConfiguration.get(c);
        touchSlop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity();
        maxFling = vc.getScaledMaximumFlingVelocity();
        barPaint.setStyle(Paint.Style.FILL);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(1);
        cursorPaint.setColor(CURSOR);
        int side = Ui.dpi(8);
        setPadding(side, 0, side, 0);
    }

    // ------------------------------------------------------------------ public API

    /** Sets who hears seek events. */
    public void setListener(Listener l) { listener = l; }

    /** Updates the player position; the wave advances smoothly between calls while playing. */
    public void setPosition(long ms, long durationMs, boolean playing) {
        long now = now();
        float shownBefore = mode == IDLE && durMs > 0 ? idleShown(now) : Float.NaN;
        boolean wasEnabled = durMs > 0;
        durMs = Math.max(0, durationMs);
        basePos = clampMs(ms);
        baseTime = now;
        this.playing = playing;
        boolean enabled = durMs > 0;
        if (enabled != wasEnabled) {
            if (!enabled) { if (mode == DRAG) cancelTouch(now); else mode = IDLE; }
            retarget(now);
        }
        if (mode == IDLE) {
            if (shownBefore == shownBefore && enabled) setCorr(shownBefore, now);
            else corr = 0;
        }
        startTicking();
        invalidate();
    }

    /** Starts or freezes the frame-clock advance without a new position. */
    public void setPlaying(boolean playing) {
        if (this.playing == playing) return;
        long now = now();
        basePos = clampMs(predictedMs(now));
        baseTime = now;
        this.playing = playing;
        startTicking();
    }

    /** Sets the wave values (0..1, any length, resampled to 100), or null for none / placeholder. */
    public void setWave(float[] values) {
        long now = now();
        if (values == null) {
            if (!hasData) return;
            hasData = false;
        } else {
            WaveMath.resample(values, scratch);
            if (hasData && Arrays.equals(scratch, data)) return;
            System.arraycopy(scratch, 0, data, 0, N);
            hasData = true;
            kind = -1; // force a morph even if the previous kind was also data
        }
        retarget(now);
        startTicking();
        invalidate();
    }

    /** Tints the played bars with this colour at 60% alpha; 0 restores the theme grey. */
    public void setAccent(int colorOrZero) {
        int c = colorOrZero == 0 ? PLAYED : (colorOrZero & 0x00FFFFFF) | 0x99000000;
        if (c == playedColor) return;
        playedColor = c;
        invalidate();
    }

    /** Returns the position under the cursor right now, in ms. */
    public long getShownPositionMs() {
        if (durMs <= 0) return 0;
        float s = Ease.clamp(shownAt(now()), 0, lenPx);
        return Math.round((double) s / lenPx * durMs);
    }

    /** Returns true while the user is holding the wave. */
    public boolean isSeeking() { return mode == DRAG; }

    // ------------------------------------------------------------------ position model

    private static long now() { return AnimationUtils.currentAnimationTimeMillis(); }

    private long clampMs(long ms) { return ms < 0 ? 0 : ms > durMs ? durMs : ms; }

    private long predictedMs(long now) {
        long p = basePos + (playing ? Math.max(0, now - baseTime) : 0);
        return clampMs(p);
    }

    private float playerPx(long now) {
        if (durMs <= 0) return 0;
        return (float) ((double) predictedMs(now) / durMs * lenPx);
    }

    private long pxToMs(float px) {
        if (durMs <= 0) return 0;
        return Math.round((double) Ease.clamp(px, 0, lenPx) / lenPx * durMs);
    }

    private void setCorr(float shown, long now) {
        corr = shown - playerPx(now);
        if (Math.abs(corr) < 0.01f) corr = 0;
        corrStart = now;
    }

    private float idleShown(long now) {
        float px = playerPx(now);
        if (corr != 0) {
            float t = (now - corrStart) / (float) JUMP_MS;
            if (t >= 1) corr = 0;
            else px += corr * (1 - Math.max(0, t));
        }
        return px;
    }

    /** Shown scroll in px at time now; also moves fling and spring on to their next phase. */
    private float shownAt(long now) {
        switch (mode) {
            case DRAG:
                return WaveMath.mapRaw(raw, lenPx, k5);
            case FLING: {
                float el = now - flingStart;
                raw = flingFrom + WaveMath.flingDistance(flingV, el);
                float s = WaveMath.mapRaw(raw, lenPx, k5);
                if (el < flingT) return s;
                if (s < 0 || s > lenPx) startSpring(s, now);
                else { mode = IDLE; setCorr(s, now); }
                return shownAt(now);
            }
            case SPRING: {
                float t = (now - springStart) / (float) springDur;
                if (t < 1) return Ease.lerp(springFrom, springTo, Ease.WAVE.getInterpolation(Math.max(0, t)));
                mode = IDLE;
                setCorr(springTo, now);
                return idleShown(now);
            }
            default:
                return idleShown(now);
        }
    }

    private void startSpring(float shown, long now) {
        mode = SPRING;
        springFrom = shown;
        springTo = shown < 0 ? 0 : lenPx;
        springStart = now;
        springDur = WaveMath.springMs(springTo - springFrom);
    }

    // ------------------------------------------------------------------ wave data morph

    private float morphT(long now) {
        if (morphStart == Long.MIN_VALUE) return 1;
        float t = (now - morphStart) / (float) morphDur;
        return t >= 1 ? 1 : Ease.OUT_CUBIC.getInterpolation(Math.max(0, t));
    }

    private void retarget(long now) {
        int k = hasData ? 2 : durMs > 0 ? 1 : 0;
        if (k == kind) return;
        float e = morphT(now);
        for (int i = 0; i < N; i++) from[i] = from[i] + (to[i] - from[i]) * e;
        if (k == 2) System.arraycopy(data, 0, to, 0, N);
        else if (k == 1) WaveMath.placeholder(to);
        else Arrays.fill(to, 0);
        kind = k;
        morphDur = k == 0 ? MORPH_NONE_MS : MORPH_MS;
        morphStart = now;
    }

    // ------------------------------------------------------------------ frame loop

    private void startTicking() {
        if (ticking || !isAttachedToWindow()) return;
        ticking = true;
        postOnAnimation(tick);
    }

    private void onTick() {
        if (!isAttachedToWindow() || !isShown()) { ticking = false; return; }
        long now = now();
        float s = shownAt(now);
        boolean anim = morphStart != Long.MIN_VALUE && now - morphStart < morphDur
                || cursorStart != Long.MIN_VALUE && now - cursorStart < PRESS_MS
                || corr != 0 || mode == FLING || mode == SPRING;
        boolean moving = mode == IDLE && playing && durMs > 0 && basePos < durMs;
        if (anim || Math.abs(s - lastDrawn) >= 0.2f || lastDrawn != lastDrawn) invalidate();
        if (anim || moving) postOnAnimation(tick);
        else ticking = false;
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); startTicking(); }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        ticking = false;
        if (mode == DRAG) cancelTouch(now());
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) startTicking();
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        long now = now();
        float s = shownAt(now);
        lastDrawn = s;
        float left = getPaddingLeft(), right = getWidth() - getPaddingRight();
        float top = getPaddingTop(), bottom = getHeight() - getPaddingBottom();
        float drawH = bottom - top;
        if (right <= left || drawH <= 0) return;
        float cx = (left + right) * 0.5f, cy = (top + bottom) * 0.5f;

        float pitch, base;
        if (s < 0) {
            pitch = barW + gap * WaveMath.gapFactor(-s, k20);
            base = cx - s;
        } else if (s > lenPx) {
            float over = s - lenPx;
            pitch = barW + gap * WaveMath.gapFactor(over, k20);
            base = cx - over - ((N - 1) * pitch + barW);
        } else {
            pitch = barW + gap;
            base = cx - s;
        }

        float e = morphT(now);
        boolean enabled = durMs > 0;
        int i0 = Math.max(0, (int) Math.floor((left - barW - base) / pitch));
        int i1 = Math.min(N - 1, (int) Math.ceil((right - base) / pitch));
        for (int i = i0; i <= i1; i++) {
            float x = base + i * pitch, xr = x + barW;
            if (xr <= left || x >= right) continue;
            float frac = (Math.min(xr, right) - Math.max(x, left)) / barW;
            float v = from[i] + (to[i] - from[i]) * e;
            float h = Math.max(minH, v * drawH);
            if (h > drawH) h = drawH;
            rect.set(x, cy - h * 0.5f, xr, cy + h * 0.5f);
            if (!enabled) {
                drawBar(c, DISABLED, frac, false);
            } else if (xr <= cx) {
                drawBar(c, playedColor, frac, false);
            } else if (x >= cx) {
                drawBar(c, UNPLAYED, frac, true);
            } else {
                int sc = c.save();
                c.clipRect(x - 1, rect.top - 1, cx, rect.bottom + 1);
                drawBar(c, playedColor, frac, false);
                c.restoreToCount(sc);
                sc = c.save();
                c.clipRect(cx, rect.top - 1, xr + 1, rect.bottom + 1);
                drawBar(c, UNPLAYED, frac, true);
                c.restoreToCount(sc);
            }
        }

        float cp = cursorValue(now);
        if (cp > 0) {
            float sc = Ease.lerp(0.55f, 1f, cp);
            float hw = cursorW * sc * 0.5f, hh = drawH * sc * 0.5f;
            cursorPaint.setAlpha(Math.round(255 * cp));
            c.drawRect(cx - hw, cy - hh, cx + hw, cy + hh, cursorPaint);
        }
    }

    private void drawBar(Canvas c, int color, float frac, boolean rim) {
        barPaint.setColor(color);
        barPaint.setAlpha(Math.round(Color.alpha(color) * frac));
        c.drawRoundRect(rect, radius, radius, barPaint);
        if (rim) {
            rimPaint.setColor(UNPLAYED_RIM);
            rimPaint.setAlpha(Math.round(Color.alpha(UNPLAYED_RIM) * frac));
            rimRect.set(rect.left + 0.5f, rect.top + 0.5f, rect.right - 0.5f, rect.bottom - 0.5f);
            float r = radius - 0.5f;
            c.drawRoundRect(rimRect, r, r, rimPaint);
        }
    }

    // ------------------------------------------------------------------ cursor

    private float cursorValue(long now) {
        if (cursorStart == Long.MIN_VALUE) return cursorTo;
        float t = (now - cursorStart) / (float) PRESS_MS;
        if (t >= 1) return cursorTo;
        return Ease.lerp(cursorFrom, cursorTo, Ease.DECEL1.getInterpolation(Math.max(0, t)));
    }

    private void animateCursor(float target, long now) {
        if (target == cursorTo) return;
        cursorFrom = cursorValue(now);
        cursorTo = target;
        cursorStart = now;
        startTicking();
    }

    // ------------------------------------------------------------------ touch

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (durMs <= 0 || !isEnabled()) return false;
            long now = now();
            float s = shownAt(now);
            mode = DRAG;
            corr = 0;
            raw = WaveMath.unmapShown(s, lenPx, k5);
            pointerId = ev.getPointerId(0);
            downX = lastX = ev.getX();
            downY = ev.getY();
            tracking = true;
            dragging = false;
            ignoring = false;
            if (vt == null) vt = VelocityTracker.obtain(); else vt.clear();
            vt.addMovement(ev);
            animateCursor(1, now);
            lastPreview = Long.MIN_VALUE;
            if (listener != null) listener.onSeekStart();
            preview();
            invalidate();
            return true;
        }
        if (!tracking) return false;
        if (vt != null) vt.addMovement(ev);
        switch (action) {
            case MotionEvent.ACTION_MOVE: {
                if (ignoring) return true;
                int idx = ev.findPointerIndex(pointerId);
                if (idx < 0) return true;
                float x = ev.getX(idx), y = ev.getY(idx);
                if (!dragging) {
                    float dx = x - downX, dy = y - downY;
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                        // vertical swipe: not a seek; let a parent take it if it wants
                        ignoring = true;
                        cancelTouch(now());
                        tracking = true;
                        return true;
                    }
                    if (Math.abs(dx) <= touchSlop) return true;
                    dragging = true;
                    lastX = x;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                raw -= x - lastX;   // finger left = forward
                lastX = x;
                preview();
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                if (ev.getPointerId(idx) == pointerId) {
                    int ni = idx == 0 ? 1 : 0;
                    pointerId = ev.getPointerId(ni);
                    lastX = ev.getX(ni);
                    downX = lastX;
                    downY = ev.getY(ni);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!ignoring) release(now());
                endTracking();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (!ignoring) {
                    if (dragging) release(now());
                    else cancelTouch(now());
                }
                endTracking();
                return true;
        }
        return true;
    }

    private void endTracking() {
        tracking = false;
        ignoring = false;
        if (vt != null) { vt.recycle(); vt = null; }
    }

    private void preview() {
        if (listener == null) return;
        long ms = pxToMs(raw);
        if (ms == lastPreview) return;
        lastPreview = ms;
        listener.onSeekPreview(ms);
    }

    /** Ends a touch that never dragged: back to following the player, no seek. */
    private void cancelTouch(long now) {
        if (mode == DRAG) {
            float s = WaveMath.mapRaw(raw, lenPx, k5);
            mode = IDLE;
            setCorr(s, now);
        }
        dragging = false;
        tracking = false;
        animateCursor(0, now);
        if (listener != null) listener.onSeekCancel();
        startTicking();
        invalidate();
    }

    /** Lifts the finger: start a glide or spring-back and send one seek to where it will land. */
    private void release(long now) {
        if (!dragging) { cancelTouch(now); return; }
        dragging = false;
        float vx = 0;
        if (vt != null) {
            vt.computeCurrentVelocity(1000, maxFling);
            vx = vt.getXVelocity(pointerId);
        }
        float s = WaveMath.mapRaw(raw, lenPx, k5);
        float land;
        if (s < 0 || s > lenPx) {
            land = s < 0 ? 0 : lenPx;
            startSpring(s, now);
        } else if (Math.abs(vx) >= minFling) {
            mode = FLING;
            flingV = -vx;
            flingFrom = raw;
            flingStart = now;
            flingT = Math.max(1, WaveMath.flingDurationMs(flingV));
            land = raw + WaveMath.flingDistance(flingV, flingT);
        } else {
            land = raw;
            mode = IDLE;
        }
        long ms = pxToMs(land);
        basePos = ms;
        baseTime = now;
        if (mode == IDLE) setCorr(s, now);
        animateCursor(0, now);
        if (listener != null) listener.onSeekCommit(ms);
        startTicking();
        invalidate();
    }
}
