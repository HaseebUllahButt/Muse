package dev.player.ui;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.view.animation.AnimationUtils;

/**
 * The wave seekbar block of the player screen (spec 1.2 item 5): a {@link WaveSeekView} with
 * {@link PlayControlsView} on its vertical centre. Touches on the controls go to the controls,
 * all other touches drag the wave. The parent should give it a 24 dp bottom margin.
 */
public class WaveBlockView extends FrameLayout {

    /** Everything the user does in the block. */
    public interface Listener {
        /** Tap on play / pause. */
        void onToggle();
        /** Long-press on play / pause. */
        void onStop();
        /** Long-press on the elapsed time: go back to 0:00. */
        void onRestart();
        /** The user let go of the wave: seek once to this time. */
        void onSeek(long ms);
        /** The wave started or stopped being held (dim the meta line etc.). */
        void onSeekingChanged(boolean seeking);
        /** Extra buttons: previous (-1) / next (+1) category. */
        default void onCategoryButton(int dir) { }
        /** Extra buttons: short jump back (-1) or forward (+1). */
        default void onSeekStep(int dir) { }
        /** Extra buttons: rewind (-1) / fast-forward (+1) held, 0 = let go. */
        default void onSeekHold(int dir) { }
    }

    /** How long a fresh seek is trusted over stale player updates that still report the old time. */
    private static final long SEEK_GUARD_MS = 1000, SEEK_MATCH_MS = 750;

    private final WaveSeekView wave;
    private final PlayControlsView controls;
    private final int maxWaveH;
    private Listener listener;

    private boolean seeking;
    private long durMs;
    private long seekMs = -1, seekAt;

    /** Creates the block with its wave and controls. Call Ui.init() first. */
    public WaveBlockView(Context c) {
        super(c);
        maxWaveH = Ui.dpi(164);
        setPadding(0, Ui.dpi(16), 0, 0);
        setClipChildren(false);
        setClipToPadding(false);

        wave = new WaveSeekView(c);
        controls = new PlayControlsView(c);
        addView(wave, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(controls, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        wave.setListener(new WaveSeekView.Listener() {
            @Override public void onSeekStart() { setSeeking(true); }
            @Override public void onSeekPreview(long ms) { controls.setTimes(ms, durMs); }
            @Override public void onSeekCommit(long ms) {
                seekMs = ms;
                seekAt = now();
                controls.setTimes(ms, durMs);
                if (listener != null) listener.onSeek(ms);
                setSeeking(false);
            }
            @Override public void onSeekCancel() {
                controls.setTimes(wave.getShownPositionMs(), durMs);
                setSeeking(false);
            }
        });
        controls.setListener(new PlayControlsView.Listener() {
            @Override public void onToggle() { if (listener != null) listener.onToggle(); }
            @Override public void onStop() { if (listener != null) listener.onStop(); }
            @Override public void onRestart() { if (listener != null) listener.onRestart(); }
            @Override public void onCategoryButton(int dir) { if (listener != null) listener.onCategoryButton(dir); }
            @Override public void onSeekStep(int dir) { if (listener != null) listener.onSeekStep(dir); }
            @Override public void onSeekHold(int dir) { if (listener != null) listener.onSeekHold(dir); }
        });
    }

    // ------------------------------------------------------------------ public API

    /** Sets who hears the user's actions. */
    public void setListener(Listener l) { listener = l; }

    /** Feeds the player position (call every 100-250 ms); the wave scrolls smoothly in between. */
    public void setPosition(long ms, long durationMs, boolean playing) {
        long now = now();
        if (seekMs >= 0) {
            long age = now - seekAt;
            long expected = seekMs + (playing ? age : 0);
            if (durationMs != durMs || age > SEEK_GUARD_MS || Math.abs(ms - expected) <= SEEK_MATCH_MS) {
                seekMs = -1;
            } else {
                ms = Math.min(expected, durationMs);
            }
        }
        durMs = durationMs;
        wave.setPosition(ms, durationMs, playing);
        if (!seeking) controls.setTimes(ms, durationMs);
    }

    /** Switches the controls between paused and playing (320 ms if animate) and starts or stops the scroll. */
    public void setPlaying(boolean playing, boolean animate) {
        controls.setPlaying(playing, animate);
        wave.setPlaying(playing);
    }

    /** Sets the wave values (0..1, any length), or null for the placeholder / flat wave. */
    public void setWave(float[] values) { wave.setWave(values); }

    /** Tints the played bars with the art accent colour; 0 for the default grey. */
    public void setAccent(int colorOrZero) { wave.setAccent(colorOrZero); }

    /** Returns true while the user holds the wave. */
    public boolean isSeeking() { return seeking; }

    /** Returns the inner wave view. */
    public WaveSeekView getWaveView() { return wave; }

    /** Returns the inner controls view. */
    public PlayControlsView getControlsView() { return controls; }

    // ------------------------------------------------------------------ internals

    private static long now() { return AnimationUtils.currentAnimationTimeMillis(); }

    private void setSeeking(boolean s) {
        if (seeking == s) return;
        seeking = s;
        controls.setSeeking(s);
        if (listener != null) listener.onSeekingChanged(s);
    }

    /** Disabled (no track): the wave and controls take no touches. */
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (!isEnabled()) return false;
        return super.dispatchTouchEvent(ev);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int pt = getPaddingTop(), pb = getPaddingBottom();
        int w = MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED
                ? getSuggestedMinimumWidth() : MeasureSpec.getSize(wSpec);
        int want = pt + maxWaveH + pb;
        int h;
        switch (MeasureSpec.getMode(hSpec)) {
            case MeasureSpec.EXACTLY: h = MeasureSpec.getSize(hSpec); break;
            case MeasureSpec.AT_MOST: h = Math.min(want, MeasureSpec.getSize(hSpec)); break;
            default: h = want;
        }
        int innerW = Math.max(0, w - getPaddingLeft() - getPaddingRight());
        int waveH = Math.max(0, Math.min(h - pt - pb, maxWaveH));
        int cw = MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(waveH, MeasureSpec.EXACTLY);
        wave.measure(cw, ch);
        controls.measure(cw, ch);
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int pl = getPaddingLeft(), pt = getPaddingTop();
        int contentH = (b - t) - pt - getPaddingBottom();
        int waveH = wave.getMeasuredHeight();
        int top = pt + Math.max(0, (contentH - waveH) / 2);
        layoutChild(wave, pl, top);
        layoutChild(controls, pl, top);
    }

    private static void layoutChild(View v, int left, int top) {
        v.layout(left, top, left + v.getMeasuredWidth(), top + v.getMeasuredHeight());
    }
}
