package dev.player.viz;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewTreeObserver;

import dev.player.Prefs;
import dev.player.audio.ColorExtractor;
import dev.player.audio.ColorMath;
import dev.player.audio.Colors;
import dev.player.library.ArtLoader;
import dev.player.library.Song;
import dev.player.playback.Player;
import dev.player.ui.CoverPagerView;
import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.Ui;

/**
 * A minimal music visualizer that sits over the cover on the player screen and replaces the art
 * while it is on. Three styles, changed by tapping: mirrored bars, a flowing wave, and a ring
 * around a round copy of the cover. Colours follow the art accent, like the wave bar.
 *
 * <p>Add it full size above the cover and call {@link #attachTo}; it follows the cover's place,
 * size and fade by itself (also when the cover flies into the mini player). It never takes
 * touches: the cover keeps its swipes and long press, and the screen forwards taps to
 * {@link #onCoverTap}.
 *
 * <p>Listening runs only while it is on, the player is playing and the cover can be seen. It draws
 * at 60 fps with a Choreographer and allocates nothing per frame.
 */
public final class VisualizerView extends View implements Player.Listener {
    public static final int STYLE_BARS = 0, STYLE_WAVE = 1, STYLE_RING = 2, STYLES = 3;
    private static final String[] STYLE_NAMES = {"BARS", "WAVE", "RING"};
    /** Saved state (settings store, see {@link Prefs}). */
    static final String PREF_ON = "viz_on", PREF_STYLE = "viz_style", PREF_ASKED = "viz_asked";
    private static final String TAG = "Viz";
    private static final int REQ_AUDIO = 0x5649;
    private static final long DOUBLE_TAP_MS = 260, SHOW_MS = 320, STYLE_MS = 380, LABEL_MS = 1100, COLOR_MS = 600;
    private static final int ART_PX = 512, COLOR_ART_PX = 256;
    /** Smoothing time constants in seconds: quick rise, slower fall. */
    private static final float ATTACK_S = 0.045f, DECAY_S = 0.24f, LEVEL_DECAY_S = 0.35f, AGC_S = 2.5f;
    private static final int BAR_HALF = 18, RING_HALF = 40, WAVE_PTS = 72;
    private static final String PERMISSION_LINE = "To move with the music, Muse needs audio access. Nothing is recorded.";

    private final Player player = Player.get();
    private final SharedPreferences prefs;
    private final VizEngine engine = new VizEngine();
    private final ColorExtractor colorExtractor = new ColorExtractor();
    private final ArtLoader art;

    // ---- state ----
    private boolean permitted;
    private boolean on, capturing, attached, windowVisible, covered, coverShown = true, askPending;
    private int style, prevStyle;
    private int silentFrames;
    private boolean synthetic;
    private long lastReopen;
    private CoverPagerView cover;
    private Song song, artRequested;

    // ---- values, all 0..1 ----
    private final float[] raw = new float[VizEngine.BANDS], target = new float[VizEngine.BANDS];
    private final float[] bands = new float[VizEngine.BANDS];
    private float level, bass, mid, high, agcPeak = 0.5f;
    private float showT, styleT = 1f, labelT, colorT = 1f;
    private final float[] phase = new float[3];
    private long lastFrame;
    private boolean frameQueued;

    // ---- colours ----
    private int accFrom = Colors.FALLBACK.accent, accTo = Colors.FALLBACK.accent;
    private int bgFrom = Colors.FALLBACK.background, bgTo = Colors.FALLBACK.background;
    private int acc, accWarm, accCool, accLight, cardBg, artPlaceholder;
    private final float[] hsl = new float[3];

    // ---- geometry ----
    private final RectF card = new RectF(), tmp = new RectF(), last = new RectF();
    private float radius = Ui.dp(18.75f), lastAlpha = -1f;
    private int lastVis = -1;

    // ---- drawing ----
    private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG), glowLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG), linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG), ringLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG), subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG), msgPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Bitmap glow = makeGlow(64);
    private final Path path = new Path();
    private final float[] lines = new float[RING_HALF * 2 * 4];
    private final float[] ringCos = new float[RING_HALF * 2], ringSin = new float[RING_HALF * 2];
    private final float[] wx = new float[WAVE_PTS], wy = new float[WAVE_PTS], wenv = new float[WAVE_PTS], wspec = new float[WAVE_PTS];
    private final Icons.IconDrawable moreIcon;
    private Bitmap artBmp;
    private BitmapShader artShader;
    private final Matrix artMatrix = new Matrix();
    private float artShaderSize = -1f;
    private CharSequence titleShown = "", subShown = "";
    private float textWidth = -1f;
    private StaticLayout msgLayout;
    private float msgWidth = -1f;
    private String msgText;

    // ---- taps ----
    private long firstTapAt;
    private Runnable pendingSingle;
    private final Runnable singleTap = this::onSingleTap;
    private final Runnable askNow = this::askPermission;

    private final Choreographer.FrameCallback frame = this::onFrame;
    private final ViewTreeObserver.OnPreDrawListener follow = () -> { followCover(); return true; };

    public VisualizerView(Context c) {
        super(c);
        prefs = Prefs.get(c);
        art = ArtLoader.get(c);
        on = prefs.getBoolean(PREF_ON, false);
        style = prevStyle = Math.floorMod(prefs.getInt(PREF_STYLE, STYLE_BARS), STYLES);
        showT = on ? 1f : 0f;
        setClickable(false);
        setFocusable(false);
        setOutlineProvider(null);
        setWillNotDraw(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        cardPaint.setStyle(Paint.Style.FILL);
        barPaint.setStyle(Paint.Style.STROKE);
        barPaint.setStrokeCap(Paint.Cap.ROUND);
        glowLinePaint.setStyle(Paint.Style.STROKE);
        glowLinePaint.setStrokeCap(Paint.Cap.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
        if (android.os.Build.VERSION.SDK_INT >= 29) fillPaint.setBlendMode(BlendMode.PLUS);
        else fillPaint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        ringLinePaint.setStyle(Paint.Style.STROKE);
        ringLinePaint.setStrokeWidth(Ui.dp(1f));
        discPaint.setStyle(Paint.Style.FILL);
        titlePaint.setColor(Ui.TEXT_PRIMARY);
        titlePaint.setTextSize(Ui.dp(16f));
        titlePaint.setTypeface(Typeface.DEFAULT_BOLD);
        subPaint.setColor(Ui.TEXT_SECONDARY);
        subPaint.setTextSize(Ui.dp(13.5f));
        labelPaint.setColor(Ui.TEXT_SECONDARY);
        labelPaint.setTextSize(Ui.dp(12f));
        labelPaint.setLetterSpacing(0.12f);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        msgPaint.setColor(Ui.TEXT_SECONDARY);
        msgPaint.setTextSize(Ui.dp(14.5f));
        moreIcon = Icons.make(c, Icons.MORE, Ui.TEXT_SECONDARY, 22);
        for (int i = 0; i < RING_HALF; i++) {
            double a = Math.PI * (i + 0.5) / RING_HALF; // from the top, clockwise; the left side mirrors it
            ringCos[i] = (float) Math.sin(a);
            ringSin[i] = (float) -Math.cos(a);
            ringCos[RING_HALF + i] = -ringCos[i];
            ringSin[RING_HALF + i] = ringSin[i];
        }
        for (int i = 0; i < WAVE_PTS; i++) {
            float u = i / (float) (WAVE_PTS - 1);
            float s = (float) Math.sin(Math.PI * u);
            wenv[i] = s * s;
        }
        updateColors(1f);
    }

    // =====================================================================================
    // Public API (hooks from the player screen)
    // =====================================================================================

    /** Follow this cover: same place, size, fade and visibility. */
    public void attachTo(CoverPagerView c) {
        cover = c;
        followCover();
    }

    /** True while the visualizer is switched on. */
    public boolean isOn() { return on; }

    /** Switches it on or off (saved). The first time it is switched on, it asks for audio access. */
    public void setOn(boolean want) {
        if (want == on) return;
        on = want;
        prefs.edit().putBoolean(PREF_ON, on).apply();
        if (on) {
            labelT = 1f;
            if (!hasPermission() && !prefs.getBoolean(PREF_ASKED, false)) {
                askPending = true;
                removeCallbacks(askNow);
                postDelayed(askNow, 700); // let the one-line reason show first
            }
        }
        refresh();
        kick();
    }

    public void toggle() { setOn(!on); }

    /**
     * Call from the cover's tap. Waits briefly for a second tap. One tap: next style when on, else
     * {@code whenOff} (open the song list). Two taps: switch on or off.
     */
    public void onCoverTap(Runnable whenOff) {
        long now = SystemClock.uptimeMillis();
        if (pendingSingle != null && now - firstTapAt < DOUBLE_TAP_MS) {
            removeCallbacks(singleTap);
            pendingSingle = null;
            toggle();
            return;
        }
        firstTapAt = now;
        pendingSingle = whenOff != null ? whenOff : singleTap; // never null while waiting
        removeCallbacks(singleTap);
        postDelayed(singleTap, DOUBLE_TAP_MS);
    }

    /** Tells it a full-screen page covers the player, so it stops listening. */
    public void setCovered(boolean c) {
        if (covered == c) return;
        covered = c;
        refresh();
    }

    /** Next style (saved), with a short cross-fade. */
    public void nextStyle() {
        prevStyle = style;
        style = (style + 1) % STYLES;
        styleT = 0f;
        labelT = 1f;
        prefs.edit().putInt(PREF_STYLE, style).apply();
        kick();
    }

    // =====================================================================================
    // Life cycle and state
    // =====================================================================================

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        player.addListener(this);
        getViewTreeObserver().addOnPreDrawListener(follow);
        onTrackChanged(player.getCurrent(), 0);
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        player.removeListener(this);
        getViewTreeObserver().removeOnPreDrawListener(follow);
        removeCallbacks(singleTap);
        removeCallbacks(askNow);
        stopCapture();
        if (frameQueued) { Choreographer.getInstance().removeFrameCallback(frame); frameQueued = false; }
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        windowVisible = v == VISIBLE;
        refresh();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) { refresh(); kick(); } // back from the permission prompt or the settings page
    }

    @Override public void onPlayStateChanged(boolean playing) { refresh(); kick(); }

    @Override public void onTrackChanged(Song s, int direction) {
        if (song != s) {
            artRequested = null;
            setArt(null);
            if (s == null) setColors(Colors.FALLBACK);
        }
        song = s;
        textWidth = -1f;
        refresh();
        invalidate();
    }

    private void loadArt(Song s) {
        artRequested = s;
        art.load(s, ART_PX, b -> { if (s == song) { setArt(b); invalidate(); } });
        art.load(s, COLOR_ART_PX, b -> {
            if (s != song) return;
            if (b == null) { setColors(Colors.FALLBACK); return; }
            colorExtractor.request(String.valueOf(s.id), b, (id, cs) -> { if (s == song) setColors(cs); });
        });
        invalidate();
    }

    private boolean hasPermission() {
        return getContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /** Asks for audio access; once Android stops asking, opens the app's settings page instead. */
    private void askPermission() {
        askPending = false;
        if (!on || hasPermission() || !(getContext() instanceof Activity)) return;
        Activity a = (Activity) getContext();
        boolean asked = prefs.getBoolean(PREF_ASKED, false);
        if (asked && !a.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            try {
                a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName())));
            } catch (RuntimeException ignored) { }
            return;
        }
        prefs.edit().putBoolean(PREF_ASKED, true).apply();
        a.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
    }

    private void onSingleTap() {
        Runnable r = pendingSingle;
        pendingSingle = null;
        if (on) {
            if (!hasPermission()) askPermission();
            else nextStyle();
        } else if (r != null && r != singleTap) {
            r.run();
        }
    }

    /** Starts or stops listening to match the current state. */
    private void refresh() {
        boolean visible = on && song != null && attached && windowVisible && coverShown && !covered;
        if (visible) {
            if (artRequested != song) loadArt(song);
            boolean was = permitted;
            permitted = hasPermission();
            if (permitted != was) invalidate();
        }
        boolean want = visible && permitted && player.isPlaying();
        if (want && !capturing) startCapture();
        else if (!want && capturing) stopCapture();
        kick();
    }

    private void startCapture() {
        capturing = true;
        silentFrames = 0;
        synthetic = false;
        boolean ok = engine.open(player.getAudioSessionId());
        lastReopen = SystemClock.uptimeMillis();
        Log.i(TAG, "capture start, session " + player.getAudioSessionId() + (ok ? "" : " (failed)"));
    }

    private void stopCapture() {
        capturing = false;
        engine.close();
        Log.i(TAG, "capture stop");
    }

    // =====================================================================================
    // Frame loop: read, smooth, animate (no allocation in here)
    // =====================================================================================

    /** Makes sure a frame is coming. */
    private void kick() {
        if (frameQueued) return;
        lastFrame = 0;
        nextFrame();
    }

    private void nextFrame() {
        if (frameQueued || !attached || !windowVisible || (!on && showT <= 0f)) return;
        frameQueued = true;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private void onFrame(long nanos) {
        frameQueued = false;
        // About 60 frames a second is enough. Skip every other frame on a 120 Hz screen.
        if (lastFrame != 0 && nanos - lastFrame < 10_000_000L) { nextFrame(); return; }
        float dt = lastFrame == 0 ? 1f / 60f : Ease.clamp((nanos - lastFrame) / 1e9f, 0f, 0.05f);
        lastFrame = nanos;

        boolean signal = false;
        float lvl = 0f;
        if (capturing) {
            if (synthetic) {
                signal = engine.fillSynthetic(raw, nanos);
            } else {
                signal = engine.poll(raw);
                silentFrames = signal ? 0 : silentFrames + 1;
                if (silentFrames > 45) {
                    if (player.isDebugMute()) {
                        // Debug only: the silent test copy plays at volume 0, so the capture is all
                        // zeros. Draw a made-up signal instead to check the visuals.
                        synthetic = true;
                        Log.i(TAG, "silent capture in test mode: using the debug test signal");
                    } else if (SystemClock.uptimeMillis() - lastReopen > 3000) {
                        // The session may have moved to a new internal player: listen again.
                        engine.open(player.getAudioSessionId());
                        lastReopen = SystemClock.uptimeMillis();
                        silentFrames = 0;
                    }
                }
            }
            lvl = signal ? engine.level : 0f;
        }

        // Auto gain: quiet songs still fill the space, loud ones do not stick to the top.
        float peak = 0f;
        for (int i = 0; i < VizEngine.BANDS; i++) if (signal && raw[i] > peak) peak = raw[i];
        agcPeak = Math.max(peak, agcPeak * (float) Math.exp(-dt / AGC_S));
        float gain = 1f / Math.max(0.4f, agcPeak);
        int last = VizEngine.BANDS - 1;
        for (int i = 0; i < VizEngine.BANDS; i++) {
            if (!signal) { target[i] = 0f; continue; }
            // Soften across neighbours, then shape so quiet bands sink and loud ones stand out.
            float v = raw[i] * 0.5f + raw[Math.max(0, i - 1)] * 0.25f + raw[Math.min(last, i + 1)] * 0.25f;
            v = VizEngine.clamp01(v * gain);
            target[i] = v * v * (1.6f - 0.6f * v) * 0.95f;
        }
        float up = 1f - (float) Math.exp(-dt / ATTACK_S), down = 1f - (float) Math.exp(-dt / DECAY_S);
        float sum = 0f;
        for (int i = 0; i < VizEngine.BANDS; i++) {
            float t = target[i], c = bands[i];
            c += (t - c) * (t > c ? up : down);
            if (c < 1e-4f) c = 0f;
            bands[i] = c;
            sum += c;
        }
        level += (lvl - level) * (lvl > level ? up : 1f - (float) Math.exp(-dt / LEVEL_DECAY_S));
        bass = avg(0, 6);
        mid = avg(7, 19);
        high = avg(20, last);
        for (int l = 0; l < 3; l++) {
            float speed = l == 0 ? 1.25f : l == 1 ? -1.7f : 2.2f;
            phase[l] = (phase[l] + dt * speed * (0.35f + 2.2f * level)) % (float) (Math.PI * 2);
        }

        // Animations.
        float showTo = on ? 1f : 0f;
        if (showT != showTo) showT = step(showT, showTo, dt * 1000f / SHOW_MS);
        if (styleT < 1f) styleT = step(styleT, 1f, dt * 1000f / STYLE_MS);
        if (labelT > 0f) labelT = step(labelT, 0f, dt * 1000f / LABEL_MS);
        if (colorT < 1f) { colorT = step(colorT, 1f, dt * 1000f / COLOR_MS); updateColors(Ease.DECEL1.getInterpolation(colorT)); }

        invalidate();
        boolean moving = capturing || sum > 0.002f || level > 0.002f || showT != showTo || styleT < 1f
                || labelT > 0f || colorT < 1f;
        if (moving && (on || showT > 0f)) nextFrame();
    }

    private float avg(int from, int to) {
        float s = 0f;
        for (int i = from; i <= to; i++) s += bands[i];
        return s / (to - from + 1);
    }

    private static float step(float v, float to, float by) {
        return v < to ? Math.min(to, v + by) : Math.max(to, v - by);
    }

    /** Spectrum read at u (0 = centre/low notes, 1 = edge/high notes), linear between bands. */
    private float spectrum(float u) {
        float x = Ease.clamp(u, 0f, 1f) * (VizEngine.BANDS - 1);
        int i = (int) x;
        if (i >= VizEngine.BANDS - 1) return bands[VizEngine.BANDS - 1];
        float f = x - i;
        return bands[i] * (1f - f) + bands[i + 1] * f;
    }

    // =====================================================================================
    // Colours and art
    // =====================================================================================

    private void setColors(Colors cs) {
        if (cs == null) cs = Colors.FALLBACK;
        if (cs.accent == accTo && cs.background == bgTo) return;
        accFrom = acc;
        bgFrom = bgNow;
        accTo = cs.accent;
        bgTo = cs.background;
        colorT = 0f;
        kick();
    }

    private int bgNow = Colors.FALLBACK.background;

    /** Works out the current colours, f = 0..1 between the old and new song. No allocation. */
    private void updateColors(float f) {
        acc = ColorMath.blend(accFrom, accTo, f);
        bgNow = ColorMath.blend(bgFrom, bgTo, f);
        ColorMath.toHsl(acc, hsl);
        float h = hsl[0], s = Math.max(hsl[1], 0.45f), l = hsl[2];
        accWarm = ColorMath.fromHsl(h - 28f, s, Math.min(0.72f, l + 0.04f));
        accCool = ColorMath.fromHsl(h + 32f, s, l);
        accLight = ColorMath.fromHsl(h, Math.min(1f, s * 0.6f), Math.min(0.9f, l + 0.2f));
        cardBg = ColorMath.blend(bgNow, 0xFF050505, 0.45f);
        artPlaceholder = ColorMath.blend(cardBg, acc, 0.2f);
    }

    private void setArt(Bitmap b) {
        if (b == artBmp) return;
        artBmp = b;
        artShader = b == null || b.isRecycled() ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        artPaint.setShader(artShader);
        artShaderSize = -1f;
    }

    // =====================================================================================
    // Following the cover
    // =====================================================================================

    /** Copies the cover's rect (with its move, scale and fade) and visibility. */
    private void followCover() {
        float alpha = 1f;
        int vis = VISIBLE;
        if (cover != null) {
            cover.getCoverRect(tmp);
            float s = cover.getScaleX();
            float px = cover.getPivotX(), py = cover.getPivotY();
            float ox = cover.getLeft() + cover.getTranslationX() - getLeft();
            float oy = cover.getTop() + cover.getTranslationY() - getTop();
            tmp.set(ox + px + (tmp.left - px) * s, oy + py + (tmp.top - py) * s,
                    ox + px + (tmp.right - px) * s, oy + py + (tmp.bottom - py) * s);
            radius = Ui.dp(18.75f) * s;
            alpha = cover.getAlpha();
            vis = cover.getVisibility();
            if (tmp.isEmpty()) vis = INVISIBLE;
        } else {
            float size = Math.min(getWidth(), getHeight()) - Ui.dp(16f);
            tmp.set((getWidth() - size) / 2f, (getHeight() - size) / 2f, (getWidth() + size) / 2f, (getHeight() + size) / 2f);
        }
        boolean shown = vis == VISIBLE && alpha > 0.01f;
        if (!tmp.equals(last) || alpha != lastAlpha || vis != lastVis) {
            last.set(tmp);
            card.set(tmp);
            lastAlpha = alpha;
            lastVis = vis;
            setAlpha(alpha);
            invalidate();
        }
        if (shown != coverShown) {
            coverShown = shown;
            refresh();
        }
    }

    // =====================================================================================
    // Drawing
    // =====================================================================================

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        followCover();
    }

    @Override protected void onDraw(Canvas c) {
        if (showT <= 0f || card.isEmpty() || !coverShown || song == null) return;
        float show = Ease.DECEL2.getInterpolation(showT);
        int sv = c.save();
        if (show < 1f) {
            float s = 0.96f + 0.04f * show;
            c.scale(s, s, card.centerX(), card.centerY());
        }
        cardPaint.setColor(cardBg);
        cardPaint.setAlpha((int) (255 * show));
        c.drawRoundRect(card, radius, radius, cardPaint);

        float a = show;
        if (!permitted) {
            drawMessage(c, a);
        } else if (styleT < 1f && prevStyle != style) {
            float f = Ease.ACCEL_DECEL.getInterpolation(styleT);
            drawStyle(c, prevStyle, a * (1f - f));
            drawStyle(c, style, a * f);
        } else {
            drawStyle(c, style, a);
        }
        drawText(c, a);
        drawLabel(c, a);
        c.restoreToCount(sv);
    }

    private float textArea() { return Ui.dp(64f) * card.width() / Math.max(1f, Ui.dp(330f)); }

    /** Vertical centre for the picture: the middle of the card above the title. */
    private float centreY() { return card.top + (card.height() - textArea()) * 0.5f + Ui.dp(6f); }

    private void drawStyle(Canvas c, int st, float a) {
        if (a <= 0.004f) return;
        switch (st) {
            case STYLE_WAVE: drawWave(c, a); break;
            case STYLE_RING: drawRing(c, a); break;
            default: drawBars(c, a); break;
        }
    }

    /** Soft round light in the accent colour, behind the picture. */
    private void drawGlow(Canvas c, float cx, float cy, float rw, float rh, float alpha) {
        if (alpha <= 0.004f) return;
        glowPaint.setColor(acc);
        glowPaint.setAlpha((int) (255 * Ease.clamp(alpha, 0f, 1f)));
        // Keep the light inside the card.
        rw = Math.min(rw, card.width() * 0.5f);
        rh = Math.min(rh, Math.min(cy - card.top, card.bottom - cy));
        tmp.set(cx - rw, cy - rh, cx + rw, cy + rh);
        c.drawBitmap(glow, null, tmp, glowPaint);
    }

    /** Style 1: rounded bars, mirrored up/down and left/right (low notes in the middle). */
    private void drawBars(Canvas c, float a) {
        float pad = card.width() * 0.085f;
        float w = card.width() - 2f * pad;
        int count = BAR_HALF * 2;
        float pitch = w / count, bw = pitch * 0.52f;
        float cx = card.centerX(), cy = centreY();
        float maxHalf = Math.min(card.height() * 0.30f, cy - card.top - pad);
        drawGlow(c, cx, cy, w * 0.62f, maxHalf * (0.9f + 0.6f * level), 0.10f + 0.45f * level);

        int k = 0;
        for (int j = 0; j < BAR_HALF; j++) {
            float v = spectrum(j / (float) (BAR_HALF - 1));
            float half = v * maxHalf;
            float dx = (j + 0.5f) * pitch;
            lines[k++] = cx + dx; lines[k++] = cy - half; lines[k++] = cx + dx; lines[k++] = cy + half;
            lines[k++] = cx - dx; lines[k++] = cy - half; lines[k++] = cx - dx; lines[k++] = cy + half;
        }
        glowLinePaint.setColor(acc);
        glowLinePaint.setStrokeWidth(bw * 2.6f);
        glowLinePaint.setAlpha((int) (255 * a * (0.06f + 0.10f * level)));
        c.drawLines(lines, 0, k, glowLinePaint);
        barPaint.setStrokeWidth(bw);
        for (int j = 0, i = 0; j < BAR_HALF; j++, i += 8) {
            float v = spectrum(j / (float) (BAR_HALF - 1));
            barPaint.setColor(ColorMath.blend(acc, accLight, v * 0.6f));
            barPaint.setAlpha((int) (255 * a * (0.55f + 0.45f * v)));
            c.drawLines(lines, i, 8, barPaint);
        }
    }

    /** Style 2: three soft waves that flow sideways, lit where they cross, with a fine line on top. */
    private void drawWave(Canvas c, float a) {
        float pad = card.width() * 0.06f;
        float x0 = card.left + pad, w = card.width() - 2f * pad;
        float cy = centreY();
        float maxA = Math.min(card.height() * 0.27f, cy - card.top - pad);
        drawGlow(c, card.centerX(), cy, w * 0.6f, maxA * (0.8f + 0.7f * level), 0.08f + 0.4f * level);
        for (int i = 0; i < WAVE_PTS; i++) {
            float u = i / (float) (WAVE_PTS - 1);
            wx[i] = x0 + u * w;
            wspec[i] = spectrum(Math.abs(u - 0.5f) * 2f);
        }
        // A hairline through the middle keeps it calm when the music is quiet.
        linePaint.setColor(acc);
        linePaint.setStrokeWidth(Ui.dp(1f));
        linePaint.setAlpha((int) (255 * a * 0.18f));
        c.drawLine(x0, cy, x0 + w, cy, linePaint);

        for (int l = 2; l >= 0; l--) {
            float drive = l == 0 ? 0.55f * bass + 0.45f * level : l == 1 ? mid * 1.15f : high * 1.5f;
            float amp = maxA * (0.04f + 0.96f * Ease.clamp(drive, 0f, 1f));
            float cycles = l == 0 ? 1.5f : l == 1 ? 2.3f : 3.1f;
            for (int i = 0; i < WAVE_PTS; i++) {
                float u = i / (float) (WAVE_PTS - 1);
                float shape = 0.45f + 0.55f * wspec[i];
                wy[i] = cy + amp * wenv[i] * shape * (float) Math.sin(2 * Math.PI * cycles * u + phase[l]);
            }
            buildCurve(cy);
            int col = l == 0 ? acc : l == 1 ? accCool : accWarm;
            fillPaint.setColor(col);
            fillPaint.setAlpha((int) (255 * a * (l == 0 ? 0.46f : 0.34f)));
            c.drawPath(path, fillPaint);
            // Line along the edge (the curve part only).
            buildCurve(Float.NaN);
            linePaint.setColor(l == 0 ? accLight : col);
            linePaint.setStrokeWidth(Ui.dp(l == 0 ? 2f : 1.2f));
            linePaint.setAlpha((int) (255 * a * (l == 0 ? 0.95f : 0.55f)));
            c.drawPath(path, linePaint);
        }
    }

    /** Smooth path through (wx, wy); closed down to baseY unless it is NaN. */
    private void buildCurve(float baseY) {
        path.rewind();
        boolean closed = !Float.isNaN(baseY);
        if (closed) { path.moveTo(wx[0], baseY); path.lineTo(wx[0], wy[0]); }
        else path.moveTo(wx[0], wy[0]);
        for (int i = 1; i < WAVE_PTS - 1; i++) {
            path.quadTo(wx[i], wy[i], (wx[i] + wx[i + 1]) * 0.5f, (wy[i] + wy[i + 1]) * 0.5f);
        }
        path.lineTo(wx[WAVE_PTS - 1], wy[WAVE_PTS - 1]);
        if (closed) { path.lineTo(wx[WAVE_PTS - 1], baseY); path.close(); }
    }

    /** Style 3: the cover as a disc that breathes with the low notes, ringed by the spectrum. */
    private void drawRing(Canvas c, float a) {
        float cx = card.centerX(), cy = centreY();
        float base = card.width() * 0.235f;
        float r = base * (1f + 0.05f * bass + 0.02f * level);
        float gap = card.width() * 0.026f, maxLen = card.width() * 0.12f;
        drawGlow(c, cx, cy, (r + maxLen) * (1.05f + 0.25f * level), (r + maxLen) * (1.05f + 0.25f * level),
                0.12f + 0.45f * level);

        float rin = r + gap;
        int k = 0;
        for (int j = 0; j < RING_HALF * 2; j++) {
            int idx = j % RING_HALF;
            float v = spectrum(idx / (float) (RING_HALF - 1));
            float len = Ui.dp(0.5f) + v * maxLen;
            lines[k++] = cx + ringCos[j] * rin;
            lines[k++] = cy + ringSin[j] * rin;
            lines[k++] = cx + ringCos[j] * (rin + len);
            lines[k++] = cy + ringSin[j] * (rin + len);
        }
        float bw = (float) (2 * Math.PI * rin / (RING_HALF * 2)) * 0.45f;
        glowLinePaint.setColor(acc);
        glowLinePaint.setStrokeWidth(bw * 2.4f);
        glowLinePaint.setAlpha((int) (255 * a * (0.05f + 0.10f * level)));
        c.drawLines(lines, 0, k, glowLinePaint);
        barPaint.setStrokeWidth(bw);
        barPaint.setColor(ColorMath.blend(acc, accLight, 0.15f + 0.3f * level));
        barPaint.setAlpha((int) (255 * a * 0.92f));
        c.drawLines(lines, 0, k, barPaint);

        // The disc: cover art, or a soft accent circle when there is none.
        if (artShader != null && artBmp != null && !artBmp.isRecycled()) {
            float size = 2f * base;
            if (size != artShaderSize) {
                artShaderSize = size;
                float s = size / Math.min(artBmp.getWidth(), artBmp.getHeight());
                artMatrix.setScale(s, s);
                artMatrix.postTranslate(-artBmp.getWidth() * s / 2f, -artBmp.getHeight() * s / 2f);
                artShader.setLocalMatrix(artMatrix);
            }
            int sv = c.save();
            c.translate(cx, cy);
            float s = r / base;
            c.scale(s, s);
            artPaint.setAlpha((int) (255 * a));
            c.drawCircle(0f, 0f, base, artPaint);
            c.restoreToCount(sv);
        } else {
            discPaint.setColor(artPlaceholder);
            discPaint.setAlpha((int) (255 * a));
            c.drawCircle(cx, cy, r, discPaint);
        }
        ringLinePaint.setColor(accLight);
        ringLinePaint.setAlpha((int) (255 * a * (0.12f + 0.25f * level)));
        c.drawCircle(cx, cy, r, ringLinePaint);
    }

    /** Title and artist at the bottom-left (the cover's own pills are hidden under the card). */
    private void drawText(Canvas c, float a) {
        if (song == null) return;
        float margin = Ui.dp(18f) - Ui.dp(8f);
        float avail = card.width() - 2f * margin - Ui.dp(40f);
        if (avail != textWidth) {
            textWidth = avail;
            titleShown = TextUtils.ellipsize(song.title == null ? "" : song.title, titlePaint, Math.max(0f, avail), TextUtils.TruncateAt.END);
            subShown = TextUtils.ellipsize(song.artist == null ? "" : song.artist, subPaint, Math.max(0f, avail), TextUtils.TruncateAt.END);
        }
        float x = card.left + margin, base = card.bottom - margin - Ui.dp(4f);
        if (subShown.length() > 0) {
            subPaint.setAlpha((int) (255 * a));
            c.drawText(subShown, 0, subShown.length(), x, base, subPaint);
            base -= subPaint.getTextSize() + Ui.dp(6f);
        }
        titlePaint.setAlpha((int) (255 * a));
        c.drawText(titleShown, 0, titleShown.length(), x, base, titlePaint);
        // The cover's three-dot button still answers under the card: show where it is.
        int ix = Math.round(card.right - Ui.dp(28f)), iy = Math.round(card.bottom - Ui.dp(28f)), h = Ui.dpi(11f);
        moreIcon.setBounds(ix - h, iy - h, ix + h, iy + h);
        moreIcon.setAlpha((int) (255 * a * 0.8f));
        moreIcon.draw(c);
    }

    /** Style name at the top, for a moment after a change. */
    private void drawLabel(Canvas c, float a) {
        if (labelT <= 0f || !permitted) return;
        float f = labelT > 0.75f ? (1f - labelT) / 0.25f : Math.min(1f, labelT / 0.4f);
        labelPaint.setAlpha((int) (255 * a * f));
        c.drawText(STYLE_NAMES[style], card.centerX(), card.top + Ui.dp(30f), labelPaint);
    }

    /** No audio access yet: one short line saying why, and what a tap does. */
    private void drawMessage(Canvas c, float a) {
        String text = PERMISSION_LINE + (askPending ? "" : "\n\nTap to allow");
        float w = card.width() * 0.72f;
        if (msgLayout == null || w != msgWidth || !text.equals(msgText)) {
            msgWidth = w;
            msgText = text;
            msgLayout = StaticLayout.Builder.obtain(text, 0, text.length(), msgPaint, Math.max(1, (int) w))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(Ui.dp(3f), 1f).build();
        }
        drawGlow(c, card.centerX(), centreY(), card.width() * 0.45f, card.width() * 0.3f, 0.12f);
        msgPaint.setAlpha((int) (255 * a));
        int sv = c.save();
        c.translate(card.centerX() - w / 2f, centreY() - msgLayout.getHeight() / 2f);
        msgLayout.draw(c);
        c.restoreToCount(sv);
    }

    /** A small soft round light (alpha only), tinted by the paint colour when drawn. */
    private static Bitmap makeGlow(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8);
        int[] px = new int[size * size];
        float c = (size - 1) / 2f;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float dx = (x - c) / c, dy = (y - c) / c;
                float d2 = dx * dx + dy * dy;
                float v = d2 >= 1f ? 0f : (float) Math.exp(-d2 * 3.2f) * (1f - d2);
                px[y * size + x] = ((int) (v * 255f)) << 24;
            }
        }
        b.setPixels(px, 0, size, 0, 0, size, size);
        return b;
    }
}
