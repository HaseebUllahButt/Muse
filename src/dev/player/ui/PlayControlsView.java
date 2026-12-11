package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AnimationUtils;

/**
 * Play / pause button and time pills layered on the wave (spec 1.4, 3.2). Paused: big black circle
 * with the time pills on its sides. Playing: one capsule "1:23 [ pause ] 4:56". Touches outside the
 * drawn shapes are not taken, so they fall through to the view below.
 */
public class PlayControlsView extends View {

    /** User actions on the controls. */
    public interface Listener {
        /** Tap on play / pause. */
        void onToggle();
        /** Long-press on play / pause. */
        void onStop();
        /** Long-press on the elapsed time pill. */
        void onRestart();
        /** Extra buttons: tap on previous (-1) or next (+1) category. */
        default void onCategoryButton(int dir) { }
        /** Extra buttons: tap on rewind (-1) or fast-forward (+1): a short jump. */
        default void onSeekStep(int dir) { }
        /** Extra buttons: rewind (-1) or fast-forward (+1) held down (start) or let go (dir 0). */
        default void onSeekHold(int dir) { }
    }

    private static final long PLAY_MS = 320, SEEK_MS = 250, RIPPLE_IN_MS = 300, RIPPLE_OUT_MS = 250;
    private static final int BLACK = 0xFF000000, WHITE = 0xFFFFFFFF, RIPPLE = 0x55999999;
    private static final int NONE = 0, PLAY_PAUSE = 1, ELAPSED = 2, CAT_PREV = 3, REW = 4, FF = 5, CAT_NEXT = 6;
    private static final long EXTRA_MS = 250, HOLD_MS = 350;

    private final float maxCircle, smallCircle, gap1, pillW, pillH, startSquare, overlap, timeH, timePad,
            timeR, pauseBox, minTouch;
    private final int touchSlop;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tri = new Path();
    private final Path clip = new Path();
    private final RectF pill = new RectF();
    private final RectF elapsedR = new RectF();
    private final RectF durR = new RectF();
    private final RectF tmp = new RectF();
    private final float textBaseOffset;

    private Listener listener;

    // play-state animation (0 paused .. 1 playing), 320 ms decelerate(2)
    private float playFrom, playTo;
    private long playStart = Long.MIN_VALUE;
    // seeking animation (0 .. 1), 250 ms decelerate(1)
    private float seekFrom, seekTo;
    private long seekStart = Long.MIN_VALUE;

    // time text
    private final char[] elapsedC = new char[16], durC = new char[16];
    private int elapsedN, durN;
    private float elapsedW, durW;
    private long elapsedSec = Long.MIN_VALUE, durSec = Long.MIN_VALUE;

    // laid-out shapes for the current frame
    private float cx, cy, circleD, circleAlpha, pillScale, buttonsAlpha, playP, seekP;

    // touch
    private int target = NONE;
    private boolean longFired;
    private float downX, downY;
    private float rippleX, rippleY, rippleMax;
    private long rippleStart = Long.MIN_VALUE, rippleRelease = Long.MIN_VALUE;
    private final Runnable longPress = this::onLongPress;
    private final Runnable holdStart = this::onHoldStart;
    private boolean holding;

    // optional extra buttons (spec 1.4 "more buttons"): prev category, rewind | play | fast-forward, next category
    private final float catD = Ui.dp(36), seekD = Ui.dp(46), gap2 = Ui.dp(2), edge = Ui.dp(6);
    private final RectF catPrevR = new RectF(), rewR = new RectF(), ffR = new RectF(), catNextR = new RectF();
    private final Icons.IconDrawable[] extraIcons = new Icons.IconDrawable[4];
    private float extraFrom, extraTo;
    private long extraStart = Long.MIN_VALUE;
    private float extraP;
    private final Paint extraFill = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Creates the view. Call Ui.init() first. */
    public PlayControlsView(Context c) {
        super(c);
        maxCircle = Ui.dp(90);
        smallCircle = Ui.dp(50);
        gap1 = Ui.dp(1);
        pillW = Ui.dp(80);
        pillH = Ui.dp(25);
        startSquare = Ui.dp(28);
        overlap = Ui.dp(10);
        timeH = Ui.dp(25);
        timePad = Ui.dp(8);
        timeR = Math.min(Ui.dp(16), timeH / 2);
        pauseBox = Ui.dp(24);
        minTouch = Ui.dp(48);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        fill.setColor(BLACK);
        icon.setColor(WHITE);
        icon.setStyle(Paint.Style.FILL_AND_STROKE);
        icon.setStrokeJoin(Paint.Join.ROUND);
        text.setColor(WHITE);
        text.setTextSize(Ui.dp(14));
        text.setFontFeatureSettings("tnum");
        ripple.setColor(RIPPLE);
        Paint.FontMetrics fm = text.getFontMetrics();
        textBaseOffset = -(fm.ascent + fm.descent) / 2;
        extraFill.setColor(BLACK);
        int[] types = {Icons.CAT_PREV, Icons.REWIND, Icons.FFWD, Icons.CAT_NEXT};
        for (int i = 0; i < 4; i++) extraIcons[i] = Icons.make(c, types[i], WHITE, 20);
        setTimes(0, -1);
    }

    /** Shows or hides the extra buttons around play / pause (250 ms if animate). */
    public void setExtraButtons(boolean on, boolean animate) {
        float t = on ? 1 : 0;
        if (t == extraTo && extraStart == Long.MIN_VALUE) { if (!animate) { extraFrom = t; invalidate(); } return; }
        long now = now();
        extraFrom = animate ? extraValue(now) : t;
        extraTo = t;
        extraStart = animate ? now : Long.MIN_VALUE;
        invalidate();
    }

    /** True when the extra buttons are on. */
    public boolean hasExtraButtons() { return extraTo > 0; }

    // ------------------------------------------------------------------ public API

    /** Sets who hears taps and long-presses. */
    public void setListener(Listener l) { listener = l; }

    /** Switches between the paused circle and the playing capsule, over 320 ms if animate. */
    public void setPlaying(boolean playing, boolean animate) {
        float t = playing ? 1 : 0;
        long now = now();
        if (t == playTo && (animate || playValue(now) == t)) return;
        playFrom = animate ? playValue(now) : t;
        playTo = t;
        playStart = animate ? now : Long.MIN_VALUE;
        invalidate();
    }

    /** Sets the elapsed and total time shown in the pills; a negative or zero total shows --:--. */
    public void setTimes(long elapsedMs, long durationMs) {
        long es = Math.max(0, elapsedMs) / 1000;
        long ds = durationMs <= 0 ? -1 : durationMs / 1000;
        boolean changed = false;
        if (es != elapsedSec) {
            elapsedSec = es;
            elapsedN = WaveMath.formatTime(es * 1000, elapsedC);
            elapsedW = text.measureText(elapsedC, 0, elapsedN);
            changed = true;
        }
        if (ds != durSec) {
            durSec = ds;
            durN = WaveMath.formatTime(ds < 0 ? -1 : ds * 1000, durC);
            durW = text.measureText(durC, 0, durN);
            changed = true;
        }
        if (changed) invalidate();
    }

    /** Fades play / pause out and grows the time pills to 1.25 while the wave is dragged. */
    public void setSeeking(boolean seeking) {
        float t = seeking ? 1 : 0;
        if (t == seekTo) return;
        long now = now();
        seekFrom = seekValue(now);
        seekTo = t;
        seekStart = now;
        if (seeking) cancelPress(now);
        invalidate();
    }

    // ------------------------------------------------------------------ animation values

    private static long now() { return AnimationUtils.currentAnimationTimeMillis(); }

    private float playValue(long now) {
        if (playStart == Long.MIN_VALUE) return playTo;
        float t = (now - playStart) / (float) PLAY_MS;
        if (t >= 1) return playTo;
        return Ease.lerp(playFrom, playTo, Ease.DECEL2.getInterpolation(Math.max(0, t)));
    }

    private float seekValue(long now) {
        if (seekStart == Long.MIN_VALUE) return seekTo;
        float t = (now - seekStart) / (float) SEEK_MS;
        if (t >= 1) return seekTo;
        return Ease.lerp(seekFrom, seekTo, Ease.DECEL1.getInterpolation(Math.max(0, t)));
    }

    private float extraValue(long now) {
        if (extraStart == Long.MIN_VALUE) return extraTo;
        float t = (now - extraStart) / (float) EXTRA_MS;
        if (t >= 1) return extraTo;
        return Ease.lerp(extraFrom, extraTo, Ease.DECEL1.getInterpolation(Math.max(0, t)));
    }

    private boolean animating(long now) {
        return extraStart != Long.MIN_VALUE && now - extraStart < EXTRA_MS
                || playStart != Long.MIN_VALUE && now - playStart < PLAY_MS
                || seekStart != Long.MIN_VALUE && now - seekStart < SEEK_MS
                || rippleStart != Long.MIN_VALUE
                && (rippleRelease == Long.MIN_VALUE ? now - rippleStart < RIPPLE_IN_MS : now - rippleRelease < RIPPLE_OUT_MS);
    }

    // ------------------------------------------------------------------ layout of the shapes

    /** Works out every shape's place and size for time now. */
    private void layoutShapes(long now) {
        playP = playValue(now);
        seekP = seekValue(now);
        cx = getWidth() * 0.5f;
        cy = getHeight() * 0.5f;
        float d = Math.min(getHeight(), maxCircle);

        // big circle: size d -> 50 dp, scale 1 -> 0.75, hidden at the end (faded over the last quarter)
        circleD = Ease.lerp(d, smallCircle, playP) * Ease.lerp(1, 0.75f, playP);
        circleAlpha = playP >= 1 ? 0 : playP <= 0.75f ? 1 : (1 - playP) / 0.25f;

        // pause pill: 28 dp square at 1.75 -> 80 x 25 dp at 1.0
        pillScale = Ease.lerp(1.75f, 1, playP);
        float pw = Ease.lerp(startSquare, pillW, playP) * pillScale;
        float ph = Ease.lerp(startSquare, pillH, playP) * pillScale;
        pill.set(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2);

        buttonsAlpha = 1 - seekP;

        // time pills slide from the circle's sides (1 dp gap) to the pause pill's sides (-10 dp)
        float attach = Ease.lerp(d / 2 + gap1, pillW / 2 - overlap, playP);
        float ew = elapsedW + 2 * timePad, dw = durW + 2 * timePad;
        elapsedR.set(cx - attach - ew, cy - timeH / 2, cx - attach, cy + timeH / 2);
        durR.set(cx + attach, cy - timeH / 2, cx + attach + dw, cy + timeH / 2);

        // extra buttons hang off the outer sides of the time pills, 2 dp apart; shrink to fit narrow screens
        extraP = extraValue(now);
        if (extraP > 0) {
            float side = Math.min(elapsedR.left, getWidth() - durR.right) - edge;
            float k = Ease.clamp((side - 2 * gap2) / (seekD + catD), 0.6f, 1f) * Ease.lerp(0.6f, 1f, extraP);
            float slide = (1 - extraP) * Ui.dp(12);
            float sd = seekD * k, cd = catD * k;
            float x = elapsedR.left - gap2 + slide;
            rewR.set(x - sd, cy - sd / 2, x, cy + sd / 2);
            x = rewR.left - gap2;
            catPrevR.set(x - cd, cy - cd / 2, x, cy + cd / 2);
            x = durR.right + gap2 - slide;
            ffR.set(x, cy - sd / 2, x + sd, cy + sd / 2);
            x = ffR.right + gap2;
            catNextR.set(x, cy - cd / 2, x + cd, cy + cd / 2);
        }
    }

    private RectF extraRect(int i) {
        switch (i) { case 0: return catPrevR; case 1: return rewR; case 2: return ffR; default: return catNextR; }
    }

    private void drawExtras(Canvas c, float a) {
        float al = a * extraP;
        if (al <= 0.004f) return;
        for (int i = 0; i < 4; i++) {
            RectF r = extraRect(i);
            int t = CAT_PREV + i;
            boolean down = target == t;
            int sc = c.save();
            if (down) c.scale(0.9f, 0.9f, r.centerX(), r.centerY());
            extraFill.setColor(down ? 0xFF2E2E2E : BLACK);
            extraFill.setAlpha(Math.round(255 * al));
            c.drawCircle(r.centerX(), r.centerY(), r.width() / 2, extraFill);
            Icons.IconDrawable d = extraIcons[i];
            int is = Math.round(r.width() * (i == 0 || i == 3 ? 0.5f : 0.46f));
            int l = Math.round(r.centerX() - is / 2f), tp = Math.round(r.centerY() - is / 2f);
            d.setBounds(l, tp, l + is, tp + is);
            d.setAlpha(Math.round(255 * al));
            d.draw(c);
            c.restoreToCount(sc);
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        long now = now();
        layoutShapes(now);
        float a = buttonsAlpha;

        // bodies (all black, so circle and pill read as one shape while they morph)
        if (a > 0 && circleAlpha > 0) {
            fill.setAlpha(Math.round(255 * a * circleAlpha));
            c.drawCircle(cx, cy, circleD / 2, fill);
        }
        if (a > 0 && playP > 0) {
            fill.setAlpha(Math.round(255 * a));
            float r = pill.height() / 2;
            c.drawRoundRect(pill, r, r, fill);
        }

        // ripple on the play / pause shape
        if (a > 0 && rippleStart != Long.MIN_VALUE) drawRipple(c, now, a);

        drawExtras(c, a);

        // time pills (drawn over the pause pill so the -10 dp overlap never hides text)
        float ts = Ease.lerp(1, 1.25f, seekP);
        drawTimePill(c, elapsedR, elapsedC, elapsedN, elapsedW, ts);
        drawTimePill(c, durR, durC, durN, durW, ts);

        // icons cross-fade on top
        if (a > 0 && playP < 1 && circleAlpha > 0) drawPlayIcon(c, a * (1 - playP));
        if (a > 0 && playP > 0) drawPauseIcon(c, a * playP);

        if (animating(now)) postInvalidateOnAnimation();
        else if (rippleRelease != Long.MIN_VALUE) { rippleStart = rippleRelease = Long.MIN_VALUE; }
    }

    private void drawTimePill(Canvas c, RectF r, char[] chars, int n, float w, float scale) {
        int sc = c.save();
        c.scale(scale, scale, r.centerX(), r.centerY());
        fill.setAlpha(255);
        c.drawRoundRect(r, timeR, timeR, fill);
        c.drawText(chars, 0, n, r.centerX() - w / 2, r.centerY() + textBaseOffset, text);
        c.restoreToCount(sc);
    }

    private void drawPlayIcon(Canvas c, float alpha) {
        float h = circleD * 0.36f;
        float w = h * 0.866f;
        float xl = cx - w / 3;      // centroid on the circle centre
        tri.reset();
        tri.moveTo(xl, cy - h / 2);
        tri.lineTo(xl + w, cy);
        tri.lineTo(xl, cy + h / 2);
        tri.close();
        icon.setStrokeWidth(h * 0.1f);
        icon.setAlpha(Math.round(255 * alpha));
        c.drawPath(tri, icon);
    }

    private void drawPauseIcon(Canvas c, float alpha) {
        float u = pauseBox * pillScale / 24f;   // one unit of the 24 dp icon box
        float bw = 4 * u, bh = 14 * u, r = u;
        icon.setStrokeWidth(0);
        icon.setAlpha(Math.round(255 * alpha));
        tmp.set(cx - 6 * u, cy - bh / 2, cx - 6 * u + bw, cy + bh / 2);
        c.drawRoundRect(tmp, r, r, icon);
        tmp.set(cx + 2 * u, cy - bh / 2, cx + 2 * u + bw, cy + bh / 2);
        c.drawRoundRect(tmp, r, r, icon);
    }

    private void drawRipple(Canvas c, long now, float a) {
        float t = Math.min(1, (now - rippleStart) / (float) RIPPLE_IN_MS);
        float rad = rippleMax * Ease.DECEL1.getInterpolation(t);
        float al = 1;
        if (rippleRelease != Long.MIN_VALUE) {
            al = 1 - Math.min(1, (now - rippleRelease) / (float) RIPPLE_OUT_MS);
        }
        if (al <= 0) return;
        clip.reset();
        if (circleAlpha > 0) clip.addCircle(cx, cy, circleD / 2, Path.Direction.CW);
        if (playP > 0) { float r = pill.height() / 2; clip.addRoundRect(pill, r, r, Path.Direction.CW); }
        int sc = c.save();
        c.clipPath(clip);
        ripple.setAlpha(Math.round((RIPPLE >>> 24) * al * a));
        c.drawCircle(rippleX, rippleY, rad, ripple);
        c.restoreToCount(sc);
    }

    // ------------------------------------------------------------------ touch

    private int hit(float x, float y) {
        if (seekP >= 0.5f) return NONE;
        float halfTouch = minTouch / 2;
        if (extraP > 0.5f) {
            for (int i = 0; i < 4; i++) {
                RectF r = extraRect(i);
                if (r.isEmpty()) continue;
                float rad = Math.max(r.width() / 2 + gap2, halfTouch * 0.85f), dx = x - r.centerX(), dy = y - r.centerY();
                if (Math.abs(dx) <= r.width() / 2 + gap2 && dy * dy <= rad * rad) return CAT_PREV + i;
            }
        }
        if (expandedContains(elapsedR, x, y, halfTouch)) return ELAPSED;
        if (circleAlpha > 0) {
            float r = Math.max(circleD / 2, halfTouch);
            float dx = x - cx, dy = y - cy;
            if (dx * dx + dy * dy <= r * r) return PLAY_PAUSE;
        }
        if (playP > 0 && expandedContains(pill, x, y, halfTouch)) return PLAY_PAUSE;
        return NONE;
    }

    private static boolean expandedContains(RectF r, float x, float y, float halfMin) {
        float top = Math.min(r.top, r.centerY() - halfMin), bottom = Math.max(r.bottom, r.centerY() + halfMin);
        return x >= r.left && x <= r.right && y >= top && y <= bottom;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        long now = now();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                layoutShapes(now);
                float x = ev.getX(), y = ev.getY();
                target = hit(x, y);
                if (target == NONE) return false;
                longFired = false;
                downX = x;
                downY = y;
                if (target == PLAY_PAUSE) {
                    rippleX = x;
                    rippleY = y;
                    float l = Math.min(cx - circleD / 2, pill.left), r = Math.max(cx + circleD / 2, pill.right);
                    float t = Math.min(cy - circleD / 2, pill.top), b = Math.max(cy + circleD / 2, pill.bottom);
                    float fx = Math.max(x - l, r - x), fy = Math.max(y - t, b - y);
                    rippleMax = (float) Math.hypot(fx, fy);
                    rippleStart = now;
                    rippleRelease = Long.MIN_VALUE;
                    invalidate();
                }
                if (target == REW || target == FF) {
                    holding = false;
                    postDelayed(holdStart, HOLD_MS);
                    invalidate();
                } else if (target == CAT_PREV || target == CAT_NEXT) {
                    invalidate();
                } else {
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (holding) return true; // keep seeking while the finger wanders
                if (target != NONE && Math.hypot(ev.getX() - downX, ev.getY() - downY) > touchSlop) cancelPress(now);
                return true;
            case MotionEvent.ACTION_UP: {
                int t = target;
                boolean fired = longFired, held = holding;
                cancelPress(now);
                if (listener == null || fired) return true;
                if (t == PLAY_PAUSE) listener.onToggle();
                else if (t == CAT_PREV || t == CAT_NEXT) listener.onCategoryButton(t == CAT_NEXT ? 1 : -1);
                else if ((t == REW || t == FF) && !held) listener.onSeekStep(t == FF ? 1 : -1);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelPress(now);
                return true;
        }
        return true;
    }

    private void onLongPress() {
        if (target == NONE) return;
        longFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener == null) return;
        if (target == PLAY_PAUSE) listener.onStop();
        else if (target == ELAPSED) listener.onRestart();
    }

    private void onHoldStart() {
        if (target != REW && target != FF) return;
        holding = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener != null) listener.onSeekHold(target == FF ? 1 : -1);
    }

    private void cancelPress(long now) {
        removeCallbacks(longPress);
        removeCallbacks(holdStart);
        if (holding) {
            holding = false;
            if (listener != null) listener.onSeekHold(0);
        }
        if (target >= CAT_PREV) invalidate();
        target = NONE;
        if (rippleStart != Long.MIN_VALUE && rippleRelease == Long.MIN_VALUE) {
            rippleRelease = now;
            invalidate();
        }
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(longPress);
        removeCallbacks(holdStart);
        if (holding) { holding = false; if (listener != null) listener.onSeekHold(0); }
        target = NONE;
        rippleStart = rippleRelease = Long.MIN_VALUE;
        super.onDetachedFromWindow();
    }
}
