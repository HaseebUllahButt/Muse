package dev.player.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AnimationUtils;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen blurred copy of the cover behind the player (spec section 5).
 * Recipe 5.2 runs on a 32 px image on a worker thread; results are cached by key.
 * Two slots cross-fade (5.4) and a finger-driven peek blends towards a neighbour's art.
 */
public class BlurBackgroundView extends View {

    private static final int CACHE_SIZE = 8;
    private static final long FADE_NORMAL_MS = 50, FADE_LATE_MS = 250, FADE_FROM_NONE_MS = 200, FADE_TO_NONE_MS = 150;
    private static final long PEEK_IN_MS = 100;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "blur-bg");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** A finished background (null bmp = black) and the fingerprint of the art it came from. */
    private static final class Entry {
        final Bitmap bmp;
        final int fp;
        Entry(Bitmap bmp, int fp) { this.bmp = bmp; this.fp = fp; }
    }

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint black = new Paint();
    private final RectF dst = new RectF();
    private final LinkedHashMap<Object, Entry> cache = new LinkedHashMap<Object, Entry>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Object, Entry> e) { return size() > CACHE_SIZE; }
    };
    private final HashMap<Object, Integer> pending = new HashMap<>();

    // Shown state: cur fades in over old.
    private Object curKey;
    private int curFp;
    private Bitmap curBmp, oldBmp;
    private long fadeStart, fadeMs;

    // Requested state (may still be computing).
    private Object wantKey;
    private int wantFp;
    private boolean wantLate;

    // Peek towards a neighbour.
    private Object peekKey;
    private int peekFp;
    private Bitmap peekBmp;
    private boolean peekReady;
    private float peekFrac;
    private long peekStart;

    /** Creates the view in code. */
    public BlurBackgroundView(Context c) { this(c, null); }

    /** Creates the view from XML. */
    public BlurBackgroundView(Context c, AttributeSet a) {
        super(c, a);
        black.setColor(0xFF000000);
    }

    /** Shows the blurred art for key; art null = black (#000); late = art came over 500 ms after the track change. */
    public void setArt(Object key, Bitmap art, boolean late) {
        if (!isEnabled()) return;
        int fp = fingerprint(art);
        wantKey = key;
        wantFp = fp;
        wantLate = late;
        if (art == null) { show(key, 0, null, late); return; }
        Entry e = cache.get(key);
        if (e != null && e.fp == fp) { show(key, fp, e.bmp, late); return; }
        submit(key, fp, art);
    }

    /** Blends towards a neighbour's blurred art by fraction 0..1 (0 = current only); fraction 0 also pre-computes it. */
    public void setPeek(Object key, Bitmap art, float fraction) {
        if (!isEnabled()) return;
        if (key == null) { clearPeek(); return; }
        float f = Math.max(0f, Math.min(1f, fraction));
        int fp = fingerprint(art);
        boolean changed = false;
        if (!Objects.equals(key, peekKey) || fp != peekFp) {
            peekKey = key;
            peekFp = fp;
            peekStart = 0;
            changed = true;
            if (art == null) {
                peekBmp = null;
                peekReady = true;
            } else {
                Entry e = cache.get(key);
                if (e != null && e.fp == fp) {
                    peekBmp = e.bmp;
                    peekReady = true;
                } else {
                    peekBmp = null;
                    peekReady = false;
                    submit(key, fp, art);
                }
            }
        }
        if (f != peekFrac) { peekFrac = f; changed = true; }
        if (changed) invalidate();
    }

    /** Computes and caches the blurred background for key in the background, without showing it. */
    public void prefetch(Object key, Bitmap art) {
        if (!isEnabled()) return;
        if (key == null || art == null) return;
        int fp = fingerprint(art);
        Entry e = cache.get(key);
        if (e != null && e.fp == fp) return;
        submit(key, fp, art);
    }

    /** Removes the peek blend. */
    public void clearPeek() {
        boolean was = peekReady && peekFrac > 0f;
        peekKey = null;
        peekFp = 0;
        peekBmp = null;
        peekReady = false;
        peekFrac = 0f;
        if (was) invalidate();
    }

    @Override public boolean isOpaque() { return true; }

    // ---------------------------------------------------------------- state

    private void show(Object key, int fp, Bitmap bmp, boolean late) {
        if (Objects.equals(key, curKey) && fp == curFp && bmp == curBmp) return;
        if (peekReady && peekFrac > 0f && Objects.equals(key, peekKey) && fp == peekFp) {
            // The neighbour we are swiping towards becomes current: swap slots, picture stays the same.
            Object k = curKey;
            int f = curFp;
            Bitmap b = curBmp;
            curKey = key; curFp = fp; curBmp = peekBmp;
            peekKey = k; peekFp = f; peekBmp = b; peekReady = true; peekStart = 0;
            peekFrac = 1f - peekFrac;
            oldBmp = null;
            fadeMs = 0;
            invalidate();
            return;
        }
        long now = AnimationUtils.currentAnimationTimeMillis();
        long dur;
        if (bmp == null) dur = curBmp == null ? 0 : FADE_TO_NONE_MS;
        else if (curBmp == null) dur = FADE_FROM_NONE_MS;
        else dur = late ? FADE_LATE_MS : FADE_NORMAL_MS;
        // If a fade is under way and the old picture still dominates, keep it as the old one.
        boolean keepOld = fadeMs > 0 && (now - fadeStart) < fadeMs / 2;
        if (!keepOld) oldBmp = curBmp;
        curKey = key;
        curFp = fp;
        curBmp = bmp;
        fadeStart = now;
        fadeMs = dur;
        if (dur == 0) oldBmp = null;
        invalidate();
    }

    private void submit(Object key, int fp, Bitmap art) {
        Integer p = pending.get(key);
        if (p != null && p == fp) return;
        pending.put(key, fp);
        WORKER.execute(() -> {
            Bitmap out;
            try {
                out = build(art);
            } catch (Throwable t) {
                out = null;
            }
            final Bitmap r = out;
            MAIN.post(() -> onBuilt(key, fp, r));
        });
    }

    private void onBuilt(Object key, int fp, Bitmap r) {
        Integer p = pending.get(key);
        if (p != null && p == fp) pending.remove(key);
        cache.put(key, new Entry(r, fp));
        if (Objects.equals(key, wantKey) && fp == wantFp) show(key, fp, r, wantLate);
        if (!peekReady && Objects.equals(key, peekKey) && fp == peekFp) {
            peekBmp = r;
            peekReady = true;
            peekStart = AnimationUtils.currentAnimationTimeMillis(); // short ramp so it does not pop in
            if (peekFrac > 0f) invalidate();
        }
    }

    private static int fingerprint(Bitmap b) {
        return b == null ? 0 : System.identityHashCode(b) * 31 + b.getGenerationId();
    }

    /** Recipe 5.2 on a worker thread: shrink to 32 px, gradient, 5 blur passes, saturation 1.5. */
    static Bitmap build(Bitmap art) {
        Bitmap src = art;
        if (src.getConfig() == Bitmap.Config.HARDWARE) src = src.copy(Bitmap.Config.ARGB_8888, false);
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        int size = BlurPixels.SIZE;
        if (h < size) { // small art: scale up to 32 px tall with no filtering first
            int nw = Math.max(1, Math.round(w * (size / (float) h)));
            src = Bitmap.createScaledBitmap(src, nw, size, false);
            w = nw;
            h = size;
        }
        int[] t = BlurPixels.targetSize(w, h, size);
        // Halve with filtering first so the final shrink averages every source pixel.
        while (w / 2 >= t[0] * 2 && h / 2 >= t[1] * 2) {
            w /= 2;
            h /= 2;
            src = Bitmap.createScaledBitmap(src, w, h, true);
        }
        Bitmap small = (w == t[0] && h == t[1]) ? src : Bitmap.createScaledBitmap(src, t[0], t[1], true);
        int[] px = new int[t[0] * t[1]];
        small.getPixels(px, 0, t[0], 0, 0, t[0], t[1]);
        BlurPixels.process(px, t[0], t[1], BlurPixels.GRADIENT_SETTING);
        Bitmap out = Bitmap.createBitmap(t[0], t[1], Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, t[0], 0, 0, t[0], t[1]);
        out.setHasAlpha(false);
        out.prepareToDraw();
        return out;
    }

    // ---------------------------------------------------------------- drawing

    @Override protected void onDraw(Canvas c) {
        long now = AnimationUtils.currentAnimationTimeMillis();
        boolean more = false;
        float f = 1f;
        if (fadeMs > 0) {
            f = (now - fadeStart) / (float) fadeMs;
            if (f >= 1f) {
                f = 1f;
                fadeMs = 0;
                oldBmp = null;
            } else {
                if (f < 0f) f = 0f;
                more = true;
            }
        }
        if (fadeMs > 0) {
            drawLayer(c, oldBmp, 255);
            drawLayer(c, curBmp, (int) (255f * f + 0.5f));
        } else {
            drawLayer(c, curBmp, 255);
        }
        if (peekReady && peekFrac > 0f) {
            float r = 1f;
            if (peekStart > 0) {
                r = (now - peekStart) / (float) PEEK_IN_MS;
                if (r >= 1f) { r = 1f; peekStart = 0; } else { if (r < 0f) r = 0f; more = true; }
            }
            drawLayer(c, peekBmp, (int) (255f * peekFrac * r + 0.5f));
        }
        if (more) postInvalidateOnAnimation();
    }

    /** Draws one background: bitmap centre-cropped with bilinear filtering, or black. */
    private void drawLayer(Canvas c, Bitmap bmp, int alpha) {
        if (alpha <= 0) return;
        if (bmp == null || bmp.isRecycled()) {
            if (alpha >= 255) c.drawColor(0xFF000000);
            else { black.setAlpha(alpha); c.drawRect(0f, 0f, getWidth(), getHeight(), black); }
            return;
        }
        float vw = getWidth(), vh = getHeight();
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        float s = Math.max(vw / bw, vh / bh);
        float dw = bw * s, dh = bh * s;
        dst.set((vw - dw) * 0.5f, (vh - dh) * 0.5f, (vw + dw) * 0.5f, (vh + dh) * 0.5f);
        paint.setAlpha(alpha);
        c.drawBitmap(bmp, null, dst, paint);
    }
}
