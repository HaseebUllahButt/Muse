package dev.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import dev.player.audio.WaveformExtractor;
import dev.player.huddle.Huddle;
import dev.player.huddle.core.TrackInfo;
import dev.player.library.Album;
import dev.player.library.ArtLoader;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.playback.Player;
import dev.player.settings.SettingsScreen;
import dev.player.ui.BlurBackgroundView;
import dev.player.ui.CoverPagerView;
import dev.player.ui.DarkMenu;
import dev.player.ui.Ease;
import dev.player.ui.HintToast;
import dev.player.ui.Icons;
import dev.player.ui.NavCardView;
import dev.player.ui.TabBar;
import dev.player.ui.Palette;
import dev.player.ui.Ui;
import dev.player.ui.WaveBlockView;

/** Player, library and full-screen panels. Scene 0 is Playing, scene 1 is Library. */
public class MainScreen extends FrameLayout implements Player.Listener, Huddle.Listener {
    private static final int MINI_ART_PX = 144;
    private static final long NEIGHBOUR_DELAY_MS = 700, NEXT_WAVE_DELAY_MS = 4000;
    private static final long SCENE_IN_MS = 500, SCENE_OUT_MS = 250, PANEL_IN_MS = 350, PANEL_OUT_MS = 200;
    private static final String[] REPEAT_HINTS = {"Repeat off", "Repeat all", "Repeat one"};

    private final Player player = Player.get();
    private final Huddle huddle;
    private TrackInfo pendingTrack;
    private final ArtLoader art;
    private final WaveformExtractor waves;
    /** Song whose wave is shown or on its way (null = not asked yet, for example while the app was hidden). */
    private Song waveSong;
    private boolean waveDone, trackNeedsRefresh;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = this::onPrefChanged;
    private final dev.player.fx.SleepTimer.Listener sleepListener = this::updateSleepChip;
    private final Runnable libraryListener = this::onLibraryLoaded;

    private final View libraryShade, statusScrim;
    private final BlurBackgroundView backdrop;
    private Palette palette;
    private final LinearLayout playerLayer;
    private final View coverSpace;
    private final CoverPagerView cover;
    private final dev.player.viz.VisualizerView viz;
    private final EmptyState empty;
    private final LinearLayout buttons;
    private final SlotButton shuffleBtn, repeatBtn, likeBtn, sleepBtn;
    private final TextView title, artist;
    private final ImageView play;
    private final WaveBlockView wave;
    private final LibraryPages library;
    private final NavCardView nav;
    private final TabBar tabs;
    private final HintToast hint;
    private final FrameLayout panelHost;
    private final View panelScrim;
    private final ArrayList<View> panels = new ArrayList<>();
    private DarkMenu menu;
    private View permissionView;
    private boolean folderStep;

    private float scene;
    private ValueAnimator sceneAnim;
    private boolean swipeChange; // the next onTrackChanged came from a swipe, the pager already moved
    /**
     * Track index the user swiped to, waiting for the cover to settle (-1 = none). Opening a song blocks the
     * main thread for tens of ms, so it starts once the covers are still instead of stalling the settle.
     */
    private int pendingSwipe = -1;
    private int statusTop, navBottom, coverH, debugShrink;
    private boolean fileMissing, layersOn;
    private final RectF r0 = new RectF(), r1 = new RectF(), launchRect = new RectF();
    private boolean launchFromRow; // the running scene change grows the cover out of a list row

    public MainScreen(Context c) {
        super(c);
        Ui.init(c);
        huddle = Huddle.get(c);
        art = ArtLoader.get(c);
        waves = new WaveformExtractor(c);
        prefs = Prefs.get(c);

        backdrop = new BlurBackgroundView(c);
        backdrop.setForeground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x9C000000, 0x46000000, 0x62000000, 0xAD000000, 0xCE000000}));
        addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        libraryShade = new View(c);
        libraryShade.setAlpha(0f);
        addView(libraryShade, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // ---- player scene ----
        playerLayer = new LinearLayout(c);
        playerLayer.setOrientation(LinearLayout.VERTICAL);
        playerLayer.setClipChildren(false);
        playerLayer.setClipToPadding(false);
        addView(playerLayer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout header = row(c);
        header.setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        ImageView down = icon(R.drawable.muse_down, "Library", 24, () -> selectTab(TabBar.LIBRARY));
        header.addView(down, square(48));
        header.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        header.addView(new dev.player.huddle.TalkButton(c), new LinearLayout.LayoutParams(-2, Ui.dpi(48)));
        header.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView menuButton = icon(0, "More options", 24, this::showAppMenu);
        menuButton.setImageDrawable(Icons.make(c, Icons.MORE, Ui.TEXT_PRIMARY, 24));
        header.addView(menuButton, square(48));
        playerLayer.addView(header, new LinearLayout.LayoutParams(-1, Ui.dpi(52)));

        coverSpace = new View(c); // the cover itself floats above the nav card so it can fly into the mini player
        playerLayer.addView(coverSpace, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(360)));

        LinearLayout details = row(c);
        details.setPadding(Ui.dpi(22), 0, Ui.dpi(15), 0);
        LinearLayout names = new LinearLayout(c);
        names.setOrientation(LinearLayout.VERTICAL);
        title = label(c, "", 25, Ui.TEXT_PRIMARY, true);
        title.setLetterSpacing(-.025f);
        artist = label(c, "", 16, Ui.TEXT_SECONDARY, false);
        for (TextView text : new TextView[]{title, artist}) {
            text.setSingleLine();
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setIncludeFontPadding(false);
            names.addView(text);
        }
        names.setOnClickListener(v -> showTrackMenu(false));
        details.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        playerLayer.addView(details, new LinearLayout.LayoutParams(-1, Ui.dpi(66)));

        wave = new WaveBlockView(c, player::seekTo);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, Ui.dpi(62));
        wlp.leftMargin = wlp.rightMargin = Ui.dpi(22);
        playerLayer.addView(wave, wlp);

        buttons = row(c);
        buttons.setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        shuffleBtn = slot(Icons.SHUFFLE, "Shuffle", v -> {
            player.setShuffle(!player.getShuffle());
            hint(player.getShuffle() ? "Shuffle on" : "Shuffle off", Icons.SHUFFLE);
        });
        buttons.addView(skip(false), flexible());
        play = icon(R.drawable.muse_play, "Play", 36, () -> {
            if (player.getCurrent() == null) return;
            if (fileMissing) hint("This song’s file is missing", Icons.WARNING);
            player.toggle();
        });
        Ui.pressScale(play, .92f);
        play.setOnLongClickListener(v -> {
            player.pause(); player.seekTo(0); hint("Stopped", Icons.PAUSE); return true;
        });
        buttons.addView(play, square(68));
        buttons.addView(skip(true), flexible());
        repeatBtn = slot(Icons.REPEAT, "Repeat", v -> {
            int r = player.cycleRepeat();
            hint(REPEAT_HINTS[Math.max(0, Math.min(2, r))], r == Player.REPEAT_ONE ? Icons.REPEAT_ONE : Icons.REPEAT);
        });
        likeBtn = slot(Icons.HEART, "Like", v -> onLikeTapped());
        sleepBtn = slot(Icons.SLEEP, "Sleep timer", v -> openSleepTimer());
        details.addView(sleepBtn, new LinearLayout.LayoutParams(-2, Ui.dpi(40)));
        details.addView(likeBtn, square(48));
        playerLayer.addView(buttons, new LinearLayout.LayoutParams(-1, Ui.dpi(82)));

        // ---- library scene ----
        library = new LibraryPages(c);
        library.settings = this::openSettings;
        library.appMenu = this::showAppMenu;
        library.rescan = this::rescan;
        // Tapping a song opens the player: the cover grows out of the tapped row's art.
        library.setOnPlayStarted(() -> {
            boolean fromRow = scene > 0.5f && library.takeLaunchRect(this, launchRect);
            animateScene(0);
            launchFromRow = fromRow;
            if (fromRow) applyScene(scene);
        });
        library.setOnSongPressed(this::preloadArt);
        library.setBackToPlayer(new LibraryPages.BackToPlayer() {
            @Override public void onBackProgress(float p) {
                if (sceneAnim != null) sceneAnim.cancel();
                launchFromRow = false;
                setLayers(true);
                applyScene(1 - p);
            }
            @Override public void onBackRelease(boolean commit) { animateScene(commit ? 0 : 1); }
        });
        library.setVisibility(INVISIBLE);
        library.showHome();
        addView(library, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Status bar scrim over the library lists (spec 1.2: a soft dark band under the status bar).
        statusScrim = new View(c);
        statusScrim.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xCC000000, 0x00000000}));
        statusScrim.setAlpha(0f);
        addView(statusScrim, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(40)));

        // ---- nav card ----
        nav = new NavCardView(c);
        nav.setSource(new CoverSource());
        nav.setListener(new NavListener());
        addView(nav, NavCardView.layoutParams(0));
        tabs = new TabBar(c, TabBar.PLAYING, this::selectTab);
        tabs.setTranslationZ(Ui.dp(1.5f));
        addView(tabs, new LayoutParams(-1, -2, Gravity.BOTTOM));

        // ---- the cover, above the nav card (it flies into the mini player) ----
        cover = new CoverPagerView(c);
        cover.setOverlayFade(0);
        cover.setButtonsVisible(false);
        cover.setSource(new CoverSource());
        cover.setListener(new CoverListener());
        cover.setPivotX(0);
        cover.setPivotY(0);
        cover.setTranslationZ(Ui.dp(2));
        addView(cover, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(360)));
        viz = new dev.player.viz.VisualizerView(c);
        viz.setTranslationZ(Ui.dp(3));
        viz.attachTo(cover);
        addView(viz, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        empty = new EmptyState(c);
        empty.setTranslationZ(Ui.dp(2));
        addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(360)));

        hint = new HintToast(c);
        hint.setTranslationZ(Ui.dp(6));
        addView(hint, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        // ---- panels (EQ, lyrics, settings...) ----
        panelHost = new PanelHost(c);
        panelHost.setTranslationZ(Ui.dp(10));
        panelScrim = new View(c);
        panelScrim.setBackgroundColor(0x99000000);
        panelScrim.setAlpha(0f);
        panelHost.addView(panelScrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        panelHost.setVisibility(GONE);
        addView(panelHost, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        setOnApplyWindowInsetsListener((v, in) -> {
            statusTop = Compat.insets(in, Compat.STATUS).top;
            navBottom = Compat.insets(in, Compat.NAV).bottom;
            applyInsets();
            return in; // panels read the insets too
        });

        player.addListener(this);
        huddle.addListener(this);
        Library.get().addListener(libraryListener);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);
        dev.player.fx.SleepTimer.get(c).addListener(sleepListener);
        applyPalette();
        applyScene(0);
        onTrackChanged(player.getCurrent(), 0);
        onShuffleRepeatChanged();
        setPlayState(player.isPlaying(), false);
    }

    /** Stops timers and listeners; call from Activity.onDestroy. */
    public void release() {
        handler.removeCallbacksAndMessages(null);
        player.removeListener(this);
        huddle.removeListener(this);
        Library.get().removeListener(libraryListener);
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener);
        dev.player.fx.SleepTimer.get(getContext()).removeListener(sleepListener);
        player.stopSeek();
        waves.shutdown();
    }

    // ---- Player screen gestures (anywhere, not only on the cover) ----
    // Swipe up = lyrics. Swipe down = the song's list. Swipe in from the left edge = back to the list.
    private static final int G_NONE = 0, G_VERT = 1, G_EDGE = 2;
    private int gMode;
    private boolean gWatch, gFromEdge, gSourceReady;
    private float gDownX, gDownY;
    private VelocityTracker gVt;

    private boolean playerGesturesOn() {
        return pendingTrack == null && scene < 0.01f && panels.isEmpty() && permissionView == null && player.getCurrent() != null
                && (menu == null || !menu.isShowing());
    }

    private static boolean hit(View v, float x, float y) {
        return v.getVisibility() == VISIBLE && x >= v.getX() && x < v.getX() + v.getWidth()
                && y >= v.getY() && y < v.getY() + v.getHeight();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                gMode = G_NONE;
                gWatch = playerGesturesOn() && !hit(nav, e.getX(), e.getY());
                gFromEdge = gWatch && e.getX() < Ui.dp(40);
                gDownX = e.getX();
                gDownY = e.getY();
                if (gWatch) { if (gVt == null) gVt = VelocityTracker.obtain(); else gVt.clear(); gVt.addMovement(e); }
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (!gWatch) return false;
                gVt.addMovement(e);
                float dx = e.getX() - gDownX, dy = e.getY() - gDownY;
                int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (Math.abs(dx) <= slop && Math.abs(dy) <= slop) return false;
                if (gFromEdge && dx > slop && dx > Math.abs(dy)) { gMode = G_EDGE; gSourceReady = false; return true; }
                // The cover runs its own up/down drag (it follows the finger); everywhere else is ours.
                if (Math.abs(dy) > Math.abs(dx) * 1.2f && !hit(cover, gDownX, gDownY)) {
                    gMode = G_VERT; gSourceReady = false; return true;
                }
                gWatch = false; // sideways: leave it to the cover pager or the wave
                return false;
            }
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (gMode == G_NONE) {
            // Touches on empty parts of the player come straight here (no child took them).
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { onInterceptTouchEvent(e); return gWatch || super.onTouchEvent(e); }
            if (gWatch && e.getActionMasked() == MotionEvent.ACTION_MOVE) onInterceptTouchEvent(e);
            if (gMode == G_NONE) return gWatch || super.onTouchEvent(e);
        }
        gVt.addMovement(e);
        float dx = e.getX() - gDownX, dy = e.getY() - gDownY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (gMode == G_EDGE) followToList(dx / Math.max(1, getWidth()));
                else if (dy > 0) followToList(dy / Math.max(1f, getHeight() * 0.6f));
                else followToList(0);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                gVt.computeCurrentVelocity(1000);
                float vx = gVt.getXVelocity() / Ui.density, vy = gVt.getYVelocity() / Ui.density;
                if (gMode == G_EDGE) {
                    boolean go = up && (vx > 500 || (vx > -500 && scene > 0.3f));
                    animateScene(go ? 1 : 0);
                } else if (dy < 0) {
                    animateScene(0);
                    if (up && (-dy > getHeight() * 0.12f || vy < -500)) openLyrics();
                } else {
                    boolean go = up && (vy > 500 || (vy > -500 && scene > 0.3f));
                    animateScene(go ? 1 : 0);
                }
                gMode = G_NONE;
                gWatch = false;
                return true;
            }
        }
        return true;
    }

    /** Drags the library over the player by p (0..1), opening the song's list the first time. */
    private void followToList(float p) {
        p = Ease.clamp(p, 0, 1);
        if (p > 0 && !gSourceReady) {
            Song cur = player.getCurrent();
            if (cur != null && cur.isExternal()) library.showQueue(); else library.showSource();
            gSourceReady = true;
            setLayers(true);
        }
        if (sceneAnim != null) sceneAnim.cancel();
        applyScene(p);
    }

    /** Handles the system back button; returns false when the app should close. */
    public boolean onBack() {
        if (menu != null && menu.isShowing()) { menu.dismiss(); return true; }
        if (!panels.isEmpty()) {
            View top = panels.get(panels.size() - 1);
            if (top instanceof dev.player.fx.EqScreen && ((dev.player.fx.EqScreen) top).onBack()) return true;
            closePanel();
            return true;
        }
        if (permissionView != null) return false;
        if (scene > 0.5f) {
            if (!library.back()) animateScene(0);
            return true;
        }
        return false;
    }

    /** Debug only: pretend the screen is shorter by px, to check small phones. */
    public void setDebugShrink(int px) {
        debugShrink = Math.max(0, px);
        applyInsets();
    }

    // =====================================================================================
    // Hooks for features on other branches. The lead swaps the bodies at merge.
    // =====================================================================================

    /** Opens the equalizer panel. */
    public void openEq() {
        showPanel(new dev.player.fx.EqScreen(getContext(), this::closePanel));
    }

    /** Opens the sleep timer dialog. */
    public void openSleepTimer() {
        dev.player.fx.SleepTimerDialog.show(getContext());
    }

    /** Time left on the sleep timer in ms, or -1 when off. */
    public long sleepTimerRemainingMs() {
        dev.player.fx.SleepTimer t = dev.player.fx.SleepTimer.get(getContext());
        return t.isActive() ? t.remainingMs() : -1;
    }

    /** Opens the lyrics for the current song (lyrics branch, already merged). */
    public void openLyrics() {
        if (player.getCurrent() == null) return;
        showPanel(new dev.player.lyrics.LyricsScreen(getContext(), this::closePanel));
    }

    /** Answers (main thread) whether the song has lyrics; drives the dot on the lyrics button. */
    public void hasLyrics(Song s, Consumer<Boolean> cb) {
        dev.player.lyrics.Lyrics.has(getContext(), s, cb);
    }

    /** True if the user liked this song (songs shared from another phone can't be liked). */
    public boolean isLiked(Song s) {
        return s != null && !s.isExternal() && dev.player.library.Stats.get(getContext()).isLiked(s.id);
    }

    /** Flips the like on this song. */
    public void toggleLike(Song s) {
        if (s == null || s.isExternal()) return;
        dev.player.library.Stats.get(getContext()).setLiked(s.id, !isLiked(s));
    }

    /** Adds the song to a playlist with the library's playlist picker. */
    public void addToPlaylist(Song s) { library.addToPlaylist(s); }

    /** Deletes the song's file at once, with a 4 s Undo bar. */
    public void deleteSong(Song s) { library.deleteSong(s); }

    /** Opens the library on its search page with the keyboard up. */
    public void openSearch() { openLibrary(library::showSearch); }

    /** File details for the song menu. */
    public void metaLineFor(Song s, Consumer<String> cb) {
        String quick = basicMetaLine(s);
        dev.player.tags.TagReader.formatLine(s, line -> cb.accept(line == null || line.isEmpty() ? quick : line));
    }

    private static String basicMetaLine(Song s) {
        int dot = s.path.lastIndexOf('.');
        String ext = dot >= 0 && dot < s.path.length() - 1 ? s.path.substring(dot + 1).toUpperCase(Locale.ROOT) : "";
        StringBuilder b = new StringBuilder(ext);
        if (s.year > 0) b.append(b.length() > 0 ? "  ·  " : "").append(s.year);
        if (!s.genre.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(s.genre);
        return b.toString();
    }

    // =====================================================================================
    // Panels: full-screen pages over everything. 350 ms in, 200 ms out. Back closes the top one.
    // =====================================================================================

    /** Shows a full-screen panel on top (slides up and fades in). */
    public void showPanel(View v) {
        if (menu != null) menu.dismiss();
        panels.add(v);
        viz.setCovered(true);
        panelHost.setVisibility(VISIBLE);
        panelHost.addView(v, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        v.setAlpha(0f);
        v.setTranslationY(Ui.dp(56));
        // The animator starts on the next frame and skips the time the first (layout) frame took, so the slide
        // itself never jumps. No hardware layer: pages like the EQ redraw while they open, and re-rendering a
        // full-screen layer every frame measured 4-10x jankier than drawing the fade directly.
        v.animate().alpha(1f).translationY(0).setDuration(PANEL_IN_MS).setInterpolator(Ease.DECEL2)
                .withEndAction(() -> { updateWindowState(); invalidate(); }).start();
        if (panels.size() == 1) panelScrim.animate().alpha(1f).setDuration(PANEL_IN_MS).setInterpolator(Ease.DECEL2).start();
        invalidate();
        requestApplyInsets();
        updateWindowState();
    }

    /** Closes the top panel (slides down a little and fades out). */
    public void closePanel() {
        if (panels.isEmpty()) return;
        View v = panels.remove(panels.size() - 1);
        viz.setCovered(!panels.isEmpty());
        v.animate().cancel();
        v.animate().alpha(0f).translationY(v.getTranslationY() + Ui.dp(32)).setDuration(PANEL_OUT_MS)
                .setInterpolator(Ease.DECEL1).withEndAction(() -> removePanelView(v)).start();
        if (panels.isEmpty()) panelScrim.animate().alpha(0f).setDuration(PANEL_OUT_MS).start();
        invalidate();
        updateWindowState();
    }

    private void removePanelView(View v) {
        panelHost.removeView(v);
        if (panels.isEmpty()) panelHost.setVisibility(GONE);
        invalidate();
    }

    /**
     * While a full-screen panel sits still on top, the player and library under it are not drawn at all
     * (they would be fully covered), so a playing wave or a fading row underneath costs nothing.
     */
    @Override protected boolean drawChild(android.graphics.Canvas c, View child, long time) {
        if (child != panelHost && panelCovers() && child.getZ() < panelHost.getZ()) return false;
        return super.drawChild(c, child, time);
    }

    private boolean panelCovers() {
        if (panels.isEmpty() || panelHost.getVisibility() != VISIBLE || ((PanelHost) panelHost).dragging) return false;
        View top = panels.get(panels.size() - 1);
        return top.getAlpha() >= 1f && top.getTranslationX() == 0f && top.getTranslationY() == 0f
                && top.getParent() == panelHost && top.getLayerType() == LAYER_TYPE_NONE;
    }

    /** Drag down anywhere on lyrics or from the top bar on other panels. Swipe right to go back. */
    private final class PanelHost extends FrameLayout {
        private static final int NONE = 0, DOWN = 1, SIDE = 2, IGNORE = -1;
        private final int slop;
        private final float topZone = Ui.dp(72);
        private VelocityTracker vt;
        private float downX, downY, startX, startY;
        private int mode;
        boolean dragging;
        private View target;

        PanelHost(Context c) {
            super(c);
            slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) { return track(e); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { track(e); return true; } // nothing falls through
            if (mode == DOWN || mode == SIDE) { drag(e); return true; }
            track(e);
            return true;
        }

        /** Watches a gesture until it is clearly a panel drag; returns true once it is. */
        private boolean track(MotionEvent e) {
            if (panels.isEmpty()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    target = panels.get(panels.size() - 1);
                    downX = e.getX();
                    downY = e.getY();
                    mode = NONE;
                    if (vt == null) vt = VelocityTracker.obtain(); else vt.clear();
                    vt.addMovement(e);
                    return false;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (mode == NONE) mode = IGNORE; // Leave pinch gestures to the panel.
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) vt.addMovement(e);
                    if (mode != NONE) return mode == DOWN || mode == SIDE;
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    if (Math.abs(dx) <= slop && Math.abs(dy) <= slop) return false;
                    if (dy > slop && dy > Math.abs(dx) * 1.2f
                            && (downY < statusTop + topZone || target instanceof dev.player.lyrics.LyricsScreen)) {
                        begin(DOWN, e);
                        return true;
                    }
                    if (dx > slop && dx > Math.abs(dy) * 2f && !canScrollLeft(target, downX, downY)) {
                        begin(SIDE, e);
                        return true;
                    }
                    mode = IGNORE;
                    return false;
                }
                default:
                    return false;
            }
        }

        private void begin(int m, MotionEvent e) {
            mode = m;
            dragging = true;
            startX = e.getX();
            startY = e.getY();
            target.animate().cancel();
            target.setAlpha(1f);
            panelScrim.animate().cancel();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            MainScreen.this.invalidate(); // draw the player again: it shows through as the panel moves
        }

        private void drag(MotionEvent e) {
            if (vt != null) vt.addMovement(e);
            float w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    float p;
                    if (mode == DOWN) {
                        float ty = Math.max(0f, e.getY() - startY);
                        target.setTranslationY(ty);
                        p = ty / h;
                    } else {
                        float tx = Math.max(0f, e.getX() - startX);
                        target.setTranslationX(tx);
                        p = tx / w;
                    }
                    if (panels.size() == 1) panelScrim.setAlpha(1f - p);
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                    float v = 0f;
                    if (vt != null && up) {
                        vt.computeCurrentVelocity(1000);
                        v = mode == DOWN ? vt.getYVelocity() : vt.getXVelocity();
                    }
                    boolean commit;
                    if (mode == DOWN) {
                        float vdp = v / Ui.density;
                        // Match the upward swipe that opens lyrics.
                        boolean lyrics = target instanceof dev.player.lyrics.LyricsScreen;
                        float speed = lyrics ? 500f : 1000f;
                        float distance = lyrics ? 0.12f : 0.25f;
                        commit = up && (vdp > speed || (target.getTranslationY() > distance * h && vdp > -speed));
                    } else {
                        commit = up && dev.player.ui.PageTransitions.shouldCommit(target.getTranslationX() / w, v);
                    }
                    finish(commit, mode, w, h);
                    mode = NONE;
                    break;
                }
                default:
                    break;
            }
        }

        private void finish(boolean commit, int m, float w, float h) {
            View v = target;
            dragging = false;
            if (commit && panels.contains(v)) {
                panels.remove(v);
                viz.setCovered(!panels.isEmpty());
                if (m == DOWN) v.animate().translationY(h).setDuration(250).setInterpolator(Ease.DECEL1);
                else v.animate().translationX(w).setDuration(250).setInterpolator(Ease.DECEL1);
                v.animate().withEndAction(() -> removePanelView(v)).start();
                if (panels.isEmpty()) panelScrim.animate().alpha(0f).setDuration(250).setInterpolator(Ease.DECEL1).start();
                updateWindowState();
            } else {
                v.animate().translationX(0f).translationY(0f).setDuration(300).setInterpolator(Ease.OUT_CUBIC)
                        .withEndAction(MainScreen.this::invalidate).start();
                if (panels.size() == 1) panelScrim.animate().alpha(1f).setDuration(300).setInterpolator(Ease.OUT_CUBIC).start();
            }
            MainScreen.this.invalidate();
        }
    }

    /** True if something under the touch can still scroll towards the left edge (it keeps the sideways drag). */
    private static boolean canScrollLeft(View v, float x, float y) {
        if (v.getVisibility() != VISIBLE) return false;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View ch = g.getChildAt(i);
                float cx = x + g.getScrollX() - ch.getLeft() - ch.getTranslationX();
                float cy = y + g.getScrollY() - ch.getTop() - ch.getTranslationY();
                if (cx < 0 || cy < 0 || cx >= ch.getWidth() || cy >= ch.getHeight()) continue;
                if (canScrollLeft(ch, cx, cy)) return true;
            }
        }
        return v.canScrollHorizontally(-1);
    }

    /** True while any panel is open. */
    public boolean hasPanel() { return !panels.isEmpty(); }

    /** Opens the system folder picker (hook lives in MainActivity). */
    public void pickMusicFolder() {
        if (getContext() instanceof MainActivity) ((MainActivity) getContext()).pickMusicFolder();
    }

    /** Opens the settings page. */
    public void openSettings() { showPanel(new SettingsScreen(getContext(), this::closePanel, this::openEq, this::openSleepTimer, this::rescan)); }

    // =====================================================================================
    // First launch: permission screen
    // =====================================================================================

    /** Shows the friendly "allow music" screen; the button runs onAllow. blocked = the system will not ask again. */
    public void showPermissionScreen(boolean blocked, Runnable onAllow) {
        folderStep = false;
        showWelcome(Icons.SONG, "Let Muse find your music", blocked
                ? "Muse needs to see the music on this phone. Tap below, open Permissions and allow Music and audio (or Files and media)."
                : "To play your songs, Muse needs to see the music on this phone.",
                blocked ? "Open app settings" : "Allow access to music", onAllow, null, null);
    }

    /** First-launch step 2: pick the folder that holds the music. onLater may be null. */
    public void showFolderStep(Runnable onPick, Runnable onLater) {
        folderStep = true;
        showWelcome(Icons.FOLDER, "Choose your music folder",
                "Pick the folder where your songs live. Muse will only show music from there. You can add more folders later in Settings.",
                "Choose folder", onPick, "Not now", onLater);
    }

    private void showWelcome(int iconType, String title, String text, String button, Runnable action,
                             String later, Runnable onLater) {
        View old = permissionView;
        Context c = getContext();
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setBackgroundColor(palette.background);
        col.setClickable(true);
        col.setPadding(Ui.dpi(32), statusTop, Ui.dpi(32), navBottom);
        ImageView icon = new ImageView(c);
        if (iconType == Icons.SONG) icon.setImageResource(c.getApplicationInfo().icon);
        else {
            icon.setImageDrawable(Icons.make(c, iconType, Ui.TEXT_PRIMARY, 44));
            icon.setScaleType(ImageView.ScaleType.CENTER);
            icon.setBackground(Ui.rounded(Ui.SURFACE, 56));
        }
        col.addView(icon, new LinearLayout.LayoutParams(Ui.dpi(112), Ui.dpi(112)));
        TextView t = label(c, title, 26, Ui.TEXT_PRIMARY, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = wrapLp();
        tl.topMargin = Ui.dpi(28);
        col.addView(t, tl);
        TextView body = label(c, text, 16, Ui.TEXT_SECONDARY, false);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(Ui.dp(3), 1f);
        LinearLayout.LayoutParams bl = wrapLp();
        bl.topMargin = Ui.dpi(12);
        col.addView(body, bl);
        TextView go = label(c, button, 16, 0xFF000000, true);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.ripple(0xFFFFFFFF, Ui.R_PILL));
        go.setPadding(Ui.dpi(28), 0, Ui.dpi(28), 0);
        Ui.pressScale(go, 0.96f);
        go.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(52));
        al.topMargin = Ui.dpi(36);
        al.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(go, al);
        if (later != null) {
            TextView l = label(c, later, 15, Ui.TEXT_SECONDARY, true);
            l.setGravity(Gravity.CENTER);
            l.setBackground(Ui.ripple(0, Ui.R_PILL));
            l.setPadding(Ui.dpi(24), 0, Ui.dpi(24), 0);
            l.setOnClickListener(v -> { if (onLater != null) onLater.run(); });
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(48));
            ll.topMargin = Ui.dpi(8);
            ll.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(l, ll);
        }
        col.setTranslationZ(Ui.dp(30));
        permissionView = col;
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (old != null) {
            // Step to step: the new page slides in over the old one.
            col.setAlpha(0f);
            col.setTranslationX(Ui.dp(48));
            col.animate().alpha(1f).translationX(0).setDuration(PANEL_IN_MS).setInterpolator(Ease.DECEL2)
                    .withEndAction(() -> removeView(old)).start();
        } else {
            col.setAlpha(0f);
            col.animate().alpha(1f).setDuration(PANEL_IN_MS).setInterpolator(Ease.DECEL2).start();
        }
        updateWindowState();
    }

    /** True while the first-launch folder step shows. */
    public boolean isFolderStep() { return permissionView != null && folderStep; }

    /** True while the permission screen shows. */
    public boolean hasPermissionScreen() { return permissionView != null; }

    /** Removes the first-launch screen (permission or folder step). */
    public void hidePermissionScreen() {
        View v = permissionView;
        if (v == null) return;
        permissionView = null;
        folderStep = false;
        v.animate().alpha(0f).setDuration(PANEL_OUT_MS).withEndAction(() -> removeView(v)).start();
        updateEmptyState();
        updateWindowState();
    }

    // =====================================================================================
    // Layout and insets
    // =====================================================================================

    private void applyInsets() {
        int h = getHeight(), w = getWidth();
        playerLayer.setPadding(0, statusTop, 0, Ui.dpi(TabBar.HEIGHT_DP) + navBottom + debugShrink);
        LayoutParams nlp = NavCardView.layoutParams(navBottom);
        nav.setLayoutParams(nlp);
        tabs.setPadding(Ui.dpi(10), 0, Ui.dpi(10), navBottom);
        LayoutParams hl = (LayoutParams) hint.getLayoutParams();
        hl.bottomMargin = navBottom + Ui.dpi(NavCardView.HEIGHT_DP + 8);
        hint.setLayoutParams(hl);
        library.setInsets(statusTop, navBottom, Ui.dpi(NavCardView.HEIGHT_DP + 8));
        nav.setExpandDistance(h > 0 ? h / 2 : Ui.dpi(400));
        statusScrim.getLayoutParams().height = Math.round(statusTop * 1.6f);
        statusScrim.requestLayout();
        if (w <= 0 || h <= 0) return;
        int top = statusTop + Ui.dpi(52);
        int available = h - top - navBottom - debugShrink - Ui.dpi(TabBar.HEIGHT_DP + 66 + 62 + 82);
        int size = Math.max(Ui.dpi(100), Math.min(w - Ui.dpi(24), available));
        int gap = Math.max(0, available - size);
        // On tall phones share the extra space between the cover, timeline and controls.
        int above = gap / 5;
        top += above;
        ((LinearLayout.LayoutParams) coverSpace.getLayoutParams()).bottomMargin = gap / 5;
        ((LinearLayout.LayoutParams) wave.getLayoutParams()).topMargin = gap / 8;
        ((LinearLayout.LayoutParams) buttons.getLayoutParams()).topMargin = gap / 8;
        ((LinearLayout.LayoutParams) buttons.getLayoutParams()).bottomMargin = gap / 5;
        buttons.requestLayout();
        if (size != coverH || ((LayoutParams) cover.getLayoutParams()).topMargin != top) {
            coverH = size;
            coverSpace.getLayoutParams().height = size + above;
            coverSpace.requestLayout();
            for (View v : new View[] {cover, empty}) {
                LayoutParams lp = (LayoutParams) v.getLayoutParams();
                lp.height = size;
                lp.topMargin = top;
                v.setLayoutParams(lp);
            }
        }
        if (permissionView != null) permissionView.setPadding(Ui.dpi(32), statusTop, Ui.dpi(32), navBottom);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        post(() -> { applyInsets(); applyScene(scene); });
    }

    private void onLibraryLoaded() {
        library.refresh();
        onTrackChanged(player.getCurrent(), 0);
    }

    private void applyPalette() {
        palette = Palette.get(getContext());
        setBackgroundColor(palette.background);
        libraryShade.setBackgroundColor(palette.background);
        library.applyPalette(palette);
        tabs.setBackgroundColor(0);
        nav.applyPalette(palette);
        title.setTextColor(palette.text);
        artist.setTextColor(palette == Palette.CLASSIC ? 0xDAFFFFFF : palette.secondary);
        play.setColorFilter(palette.background);
        play.setBackground(palette.control(true));
        backdrop.setVisibility(scene < 1f ? VISIBLE : INVISIBLE);
    }

    private void onPrefChanged(SharedPreferences p, String key) {
        if (Prefs.ONYX.equals(key)) {
            applyPalette();
        } else if (Prefs.MUSIC_FOLDERS.equals(key)) {
            updateEmptyState();
        } else if (Prefs.KEEP_SCREEN_ON.equals(key)) {
            updateWindowState();
        }
    }

    // =====================================================================================
    // Scenes: player (0) <-> library (1). The cover flies into the mini player art and back.
    // =====================================================================================

    private void applyScene(float t) {
        if (scene >= 1f && t < 1f) {      // the player comes back: show the right time from the first frame
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        scene = t;
        float inv = 1 - t;
        applyFades();
        playerLayer.setTranslationY(Ui.dp(24) * t);
        playerLayer.setVisibility(t >= 1f ? INVISIBLE : VISIBLE);
        library.setVisibility(t <= 0f ? INVISIBLE : VISIBLE); // INVISIBLE keeps its layout: no layout pass on the first frame
        library.setAlpha(Ease.clamp(t * 1.4f - 0.2f, 0, 1));
        library.setTranslationY(Ui.dp(60) * inv);
        libraryShade.setAlpha(t);
        backdrop.setVisibility(t < 1f ? VISIBLE : INVISIBLE);
        statusScrim.setAlpha(library.getAlpha());
        nav.setAlpha(t);
        nav.setMiniVisible(player.getCurrent() == null && pendingTrack == null ? 0f : t);
        empty.setAlpha(Ease.clamp(1 - t * 2.2f, 0, 1));
        empty.setVisibility(empty.active && t < 1f ? VISIBLE : GONE);
        placeCover(t);
        updateWindowState();
    }

    /** Moves and scales the cover from its square towards the mini-player art (shared element). */
    private void placeCover(float t) {
        if (pendingTrack != null) {
            cover.setVisibility(INVISIBLE);
            nav.setMiniArtAlpha(1);
            return;
        }
        if (player.getCurrent() == null || nav.getWidth() == 0) {
            cover.setTranslationX(0);
            cover.setTranslationY(0);
            cover.setScaleX(1);
            cover.setScaleY(1);
            cover.setAlpha(Ease.clamp(1 - t * 2, 0, 1));
            cover.setVisibility(t >= 1f ? INVISIBLE : VISIBLE);
            nav.setMiniArtAlpha(1);
            return;
        }
        cover.getCoverRect(r0);
        if (launchFromRow) {
            r1.set(launchRect);
        } else {
            nav.getMiniArtRect(r1);
            r1.offset(nav.getLeft(), nav.getTop());
        }
        float s = Ease.lerp(1f, r1.width() / Math.max(1f, r0.width()), t);
        float left = cover.getLeft(), top = cover.getTop();
        float x = Ease.lerp(left + r0.left, r1.left, t), y = Ease.lerp(top + r0.top, r1.top, t);
        cover.setScaleX(s);
        cover.setScaleY(s);
        cover.setTranslationX(x - left - s * r0.left);
        cover.setTranslationY(y - top - s * r0.top);
        // The cover hands over to the mini art near the end of the trip.
        float hand = Ease.clamp((t - 0.6f) / 0.35f, 0, 1);
        cover.setAlpha(1 - hand);
        cover.setVisibility(t >= 1f ? INVISIBLE : VISIBLE);
        nav.setMiniArtAlpha(t >= 1f || launchFromRow ? 1f : hand);
    }

    private void applyFades() {
        float fa = Ease.clamp(1 - scene * 2.2f, 0, 1), fs = 1 - 0.25f * scene;
        playerLayer.setAlpha(fa);
        boolean none = player.getCurrent() == null;
        buttons.setAlpha(fa * (none ? 0.35f : 1f));
        buttons.setScaleX(fs);
        buttons.setScaleY(fs);
        wave.setAlpha(fa * (none ? 0.35f : 1f));
        wave.setScaleX(fs);
        wave.setScaleY(fs);
    }

    /** Animates to the player (0, 500 ms) or the library (1, 250 ms), decelerate(2). */
    private void animateScene(float target) {
        if (sceneAnim != null) sceneAnim.cancel();
        if (target == 0 && library.searching()) library.hideKeyboard();
        launchFromRow = false;
        tabs.select(target == 0 ? TabBar.PLAYING : library.searching() ? TabBar.SEARCH : TabBar.LIBRARY);
        if (scene == target) { applyScene(target); setLayers(false); return; }
        sceneAnim = ValueAnimator.ofFloat(scene, target);
        sceneAnim.setDuration(target == 0 ? SCENE_IN_MS : SCENE_OUT_MS);
        sceneAnim.setInterpolator(Ease.DECEL2);
        sceneAnim.addUpdateListener(a -> applyScene((float) a.getAnimatedValue()));
        sceneAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                if (a != sceneAnim) return;
                launchFromRow = false;
                setLayers(false);
            }
        });
        setLayers(true);
        sceneAnim.start();
    }

    /** Hardware layers on the moving views while a scene change runs, so frames stay cheap. */
    private void setLayers(boolean on) {
        if (on == layersOn) return;
        layersOn = on;
        int type = on ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE;
        cover.setLayerType(type, null);
        library.setLayerType(type, null);
        wave.setLayerType(type, null);
        // These fade and shrink too; without a layer each one would need a fresh offscreen pass every frame.
        buttons.setLayerType(type, null);
    }

    /** A finger landed on a song row: start decoding its cover, background and mini art so the player opens with them. */
    private void preloadArt(Song s) {
        if (s == null) return;
        int coverPx = Math.round(Math.min(cover.getWidth(), cover.getHeight()) - 2 * Ui.dp(8f));
        // The cover bitmap is big: start its upload to the GPU now, so the first frame of the open does not pay for it.
        if (coverPx > 0) art.load(s, coverPx, b -> { if (b != null) b.prepareToDraw(); });
        art.load(s, MINI_ART_PX, b -> { });
    }

    private void openLibrary(Runnable prepare) {
        if (prepare != null) prepare.run();
        animateScene(1);
    }

    // =====================================================================================
    // Player events
    // =====================================================================================

    @Override public void onHuddleChanged() {
        TrackInfo requested = huddle.pendingTrack();
        if (requested != pendingTrack) onTrackChanged(player.getCurrent(), 0);
        else if (requested != null) empty.title.setText(huddle.syncText());
    }

    @Override public void onDetailsChanged(Song song) { onTrackChanged(song, 0); }

    @Override public void onTrackChanged(Song song, int direction) {
        if (isAttachedToWindow() && getWindowVisibility() != VISIBLE) {
            // Several tracks can pass while the screen is off. Draw only the current one on return.
            trackNeedsRefresh = true;
            pendingSwipe = -1;
            swipeChange = false;
            return;
        }
        trackNeedsRefresh = false;
        boolean wasPending = pendingTrack != null;
        pendingTrack = huddle.pendingTrack();
        if (pendingTrack != null) {
            // The guest's decoder still owns the previous track until the transfer completes.
            pendingSwipe = -1;
            swipeChange = fileMissing = false;
            title.setText(pendingTrack.title);
            artist.setText(pendingTrack.artist);
            backdrop.clearPeek();
            backdrop.setArt(null, null, false);
            nav.setTrack(pendingTrack.title, pendingTrack.artist, null);
            nav.setMiniVisible(scene);
            nav.setProgress(0);
            wave.setWave(null);
            waveSong = null;
            wave.setPosition(0, pendingTrack.durationMs);
            viz.setVisibility(INVISIBLE);
            placeCover(scene);
            library.setNowPlaying(null);
            updateLike(null);
            updateEmptyState();
            return;
        }
        if (wasPending) {
            viz.setVisibility(VISIBLE);
            placeCover(scene);
            direction = 0;
        }
        if (!swipeChange) pendingSwipe = -1; // a change from elsewhere wins over a swipe still settling
        nav.setMiniVisible(song == null ? 0f : scene);
        title.setText(song == null ? "" : song.title);
        artist.setText(song == null ? "" : song.artist);
        if (swipeChange) cover.notifyChanged();
        else if (direction == 0) cover.notifyChanged();
        else cover.animateToIndex(player.getIndex());
        swipeChange = false;
        library.setNowPlaying(song);
        updateEmptyState();

        if (song == null) {
            backdrop.clearPeek();
            backdrop.setArt(null, null, false);
            nav.setTrack("", "", null);
            wave.setWave(null);
            waveSong = null;
            wave.setPosition(0, 0);
            fileMissing = false;
            updateLike(null);
            updateWindowState();
            return;
        }
        fileMissing = !new File(song.path).exists();
        if (fileMissing && (direction != 0 || isShown())) hint("This song's file is missing", Icons.WARNING);
        updateLike(song);

        Bitmap mini = art.getCached(song, MINI_ART_PX);
        nav.setTrack(song.title, song.artist, mini);
        // Use the mini player's existing bitmap. The main cover stays at full resolution.
        if (mini != null) backdrop.setArt(song.id, mini, false);
        else art.load(song, MINI_ART_PX, b -> {
            if (pendingTrack != null || song != player.getCurrent()) return;
            nav.setTrack(song.title, song.artist, b);
            if (pendingSwipe < 0) backdrop.setArt(song.id, b, true);
        });

        wave.setWave(null);
        waveSong = null;
        loadWave(song);
        wave.setPosition(player.getPosition(), player.getDuration());
        handler.removeCallbacks(preloadNeighbours);
        handler.postDelayed(preloadNeighbours, NEIGHBOUR_DELAY_MS);
    }

    /** Decodes the song's wave, only while the window is visible (it reads the whole file). */
    private void loadWave(Song song) {
        if (fileMissing || getWindowVisibility() != VISIBLE) return;
        waveSong = song;
        waveDone = false;
        waves.request(song.uri(), 100, (src, h) -> {
            if (pendingTrack != null || song != player.getCurrent()) return;
            wave.setWave(h);
            waveDone = true;
        });
    }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(preloadNeighbours);
        handler.removeCallbacks(preloadNextWave);
        if (v != VISIBLE) {               // hidden: stop decoding; the current wave is asked again on return
            waves.cancel();
            if (!waveDone) waveSong = null;
            return;
        }
        Song s = player.getCurrent();
        if (trackNeedsRefresh) onTrackChanged(s, 0);
        else if (s != null && pendingTrack == null) {
            if (s != waveSong) loadWave(s);
            handler.postDelayed(preloadNeighbours, NEIGHBOUR_DELAY_MS);
        }
        updateSleepChip();
        handler.post(tick);
    }

    private final Runnable preloadNeighbours = this::preloadNeighbours;

    private void preloadNeighbours() {
        Song cur = player.getCurrent();
        if (cur == null) return;
        int i = player.getIndex();
        for (int d : new int[] {1, -1}) {
            Song s = at(i + d);
            if (s == null) continue;
            art.load(s, MINI_ART_PX, b -> backdrop.prefetch(s.id, b));
        }
        // The wave means decoding the whole song: only for the next one, and later, so it never competes with
        // an animation for the processor.
        handler.removeCallbacks(preloadNextWave);
        handler.postDelayed(preloadNextWave, NEXT_WAVE_DELAY_MS);
    }

    private final Runnable preloadNextWave = this::preloadNextWave;

    private void preloadNextWave() {
        Song s = at(player.getIndex() + 1);
        if (s != null && !s.isExternal() && getWindowVisibility() == VISIBLE) waves.request(s.uri(), 100, (src, h) -> { });
    }

    @Override public void onPlayStateChanged(boolean playing) { setPlayState(playing, true); }

    @Override public void onQueueChanged() {
        cover.notifyChanged();
    }

    @Override public void onShuffleRepeatChanged() {
        shuffleBtn.setOn(player.getShuffle());
        int r = player.getRepeat();
        repeatBtn.setIcon(r == Player.REPEAT_ONE ? Icons.REPEAT_ONE : Icons.REPEAT);
        repeatBtn.setOn(r != Player.REPEAT_OFF);
        repeatBtn.setContentDescription(REPEAT_HINTS[Math.max(0, Math.min(2, r))]);
        cover.notifyChanged();
    }

    private void setPlayState(boolean playing, boolean animate) {
        cover.setPlaying(playing, animate);
        play.setImageResource(playing ? R.drawable.muse_pause : R.drawable.muse_play);
        play.setContentDescription(playing ? "Pause" : "Play");
        nav.setPlaying(playing);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE) return;
            tabs.select(scene < .5f ? TabBar.PLAYING : library.searching() ? TabBar.SEARCH : TabBar.LIBRARY);
            int delay = 500;
            if (pendingTrack == null) {
                int position = player.getPosition(), duration = player.getDuration();
                nav.setProgress(position / (float) Math.max(1, duration));
                if (scene < 1f && player.getCurrent() != null) {
                    wave.setPosition(position, duration);
                    delay = Math.min(delay, 1015 - position % 1000);   // just after the next second
                }
            }
            handler.postDelayed(this, player.isPlaying() ? delay : 600);
        }
    };

    private void onLikeTapped() {
        Song s = player.getCurrent();
        if (s == null) return;
        toggleLike(s);
        boolean on = isLiked(s);
        updateLike(s);
        if (on) likeBtn.pop();
        hint(on ? "Liked" : "Removed from liked", on ? Icons.HEART_FILLED : Icons.HEART);
    }

    private void updateLike(Song s) {
        boolean on = isLiked(s);
        likeBtn.setIcon(on ? Icons.HEART_FILLED : Icons.HEART);
        likeBtn.setOn(on);
        likeBtn.setContentDescription(on ? "Unlike" : "Like");
        likeBtn.setEnabled(s != null);
    }

    private void updateSleepChip() {
        dev.player.fx.SleepTimer t = dev.player.fx.SleepTimer.get(getContext());
        if (t.isActive()) {
            sleepBtn.setVisibility(VISIBLE);
            sleepBtn.setOn(true);
            sleepBtn.setLabel(t.remainingText());
        } else {
            sleepBtn.setVisibility(GONE); // shown only while a timer runs; start it from the menu
            sleepBtn.setOn(false);
            sleepBtn.setLabel(null);
        }
    }

    // =====================================================================================
    // Empty states, window flags
    // =====================================================================================

    private void updateEmptyState() {
        boolean none = player.getCurrent() == null;
        Library lib = Library.get();
        if (pendingTrack != null) empty.show(Icons.PEOPLE, huddle.syncText(), null, null, null, null, null);
        else if (!none) empty.hide();
        else if (!Library.hasPermission(getContext())) empty.show(Icons.SONG, "Music access needed", "Allow access to see your songs.", null, null, null, null);
        else if (prefs.getStringSet(Prefs.MUSIC_FOLDERS, java.util.Collections.emptySet()).isEmpty())
            empty.show(Icons.FOLDER, "No music folder yet", null, "Choose music folder", this::pickMusicFolder, null, null);
        else if (!lib.isLoaded()) empty.show(Icons.REFRESH, "Looking for music…", null, null, null, null, null);
        else if (lib.songs().isEmpty()) empty.show(Icons.SONG, "No music found",
                "Copy songs into your chosen music folder, then tap Rescan.",
                "Rescan", this::rescan, null, null);
        else empty.show(Icons.SONG, "Nothing playing",
                "Pick something from your library.",
                "Open library", () -> openLibrary(library::showHome), null, null);
        applyFades();
        empty.setVisibility(empty.active && scene < 1f ? VISIBLE : GONE);
    }

    private void shuffleAll() {
        List<Song> all = new ArrayList<>(Library.get().songs());
        if (all.isEmpty()) return;
        player.play(all, new java.util.Random().nextInt(all.size()));
        if (!player.getShuffle()) player.setShuffle(true);
        hint("Shuffling " + all.size() + " songs", Icons.SHUFFLE);
    }

    private void rescan() {
        if (!Library.hasPermission(getContext())) { hint("Allow access to music first", Icons.WARNING); return; }
        if (!dev.player.library.MusicFolders.isChosen(getContext())) { pickMusicFolder(); return; }
        hint("Scanning music folders…", Icons.REFRESH);
        art.clear(); // Pick up new folder covers and retry missing artwork.
        Library.get().rescanFolders(getContext(), success -> {
            if (!success) { hint("Could not scan all music folders", Icons.WARNING); return; }
            int n = Library.get().songs().size();
            hint(n == 0 ? "No songs found" : n + (n == 1 ? " song found" : " songs found"), n == 0 ? Icons.WARNING : Icons.CHECK);
        });
    }

    /** Keep-screen-on and status bar icon colour for what is on screen now. */
    private void updateWindowState() {
        boolean onPlayer = scene < 0.5f && panels.isEmpty() && permissionView == null;
        setKeepScreenOn(onPlayer && prefs.getBoolean(Prefs.KEEP_SCREEN_ON, false));
        Compat.lightStatusIcons(this);
    }

    /** Data for the cover pager and the mini player: the current queue. */
    private class CoverSource implements CoverPagerView.Source, NavCardView.Source {
        @Override public int count() { return player.getQueue().size(); }
        @Override public int current() { return Math.max(0, shownIndex()); }
        @Override public String title(int i) { Song s = at(i); return s == null ? "" : s.title; }
        @Override public String subtitle(int i) { Song s = at(i); return s == null ? "" : s.artist; }
        @Override public void loadArt(int i, int sizePx, Consumer<Bitmap> cb) {
            Song s = at(i);
            if (s == null) { cb.accept(null); return; }
            art.load(s, sizePx, cb::accept);
        }
        @Override public String categoryName(int direction) { return MainScreen.this.categoryName(direction); }
        @Override public boolean hasLyrics() { return true; } // swipe up always opens the lyrics screen
    }

    /** The index the cover shows: the swiped-to song while it waits for the settle, else the player's. */
    private int shownIndex() { return pendingSwipe >= 0 ? pendingSwipe : player.getIndex(); }

    private Song at(int i) {
        List<Song> q = player.getQueue();
        return i >= 0 && i < q.size() ? q.get(i) : null;
    }

    private String categoryName(int dir) {
        Song cur = player.getCurrent();
        Library lib = Library.get();
        if (cur == null) return null;
        if (player.getCategory() == Player.CATEGORY_FOLDER) {
            List<Folder> all = lib.folders();
            int i = all.indexOf(lib.folderOf(cur));
            return all.isEmpty() || i < 0 ? null : all.get(Math.floorMod(i + dir, all.size())).name;
        }
        List<Album> all = lib.albums();
        int i = all.indexOf(lib.albumOf(cur));
        return all.isEmpty() || i < 0 ? null : all.get(Math.floorMod(i + dir, all.size())).title;
    }

    private class CoverListener implements CoverPagerView.Listener {
        private boolean sourceReady;

        @Override public void onTrackSelected(int index, int direction) {
            pendingSwipe = index; // played in onSettled
            Song target = at(index);
            if (target != null) backdrop.setArt(target.id, art.getCached(target, MINI_ART_PX), false);
        }
        @Override public void onSettled() {
            int i = pendingSwipe;
            if (i < 0) return;
            pendingSwipe = -1;
            if (i == player.getIndex()) return; // swiped away and back
            swipeChange = true;
            player.playAt(i);
        }
        @Override public void onCategory(int direction) {
            if (direction > 0) player.nextCategory(); else player.prevCategory();
        }
        @Override public void onTap() {
            Song s = player.getCurrent();
            if (s == null) return;
            if (viz.isOn()) { viz.nextStyle(); return; } // no double-tap: taps stay instant
            openLibrary(s.isExternal() ? library::showQueue : library::showSource);
        }
        @Override public void onLongPress() { showTrackMenu(true); }
        @Override public void onLyricsButton() { openLyrics(); }
        @Override public void onMenuButton() { showTrackMenu(false); }
        @Override public void onSwipeDown() {
            sourceReady = false;
            if (player.getCurrent() != null) animateScene(1); else animateScene(0);
        }
        @Override public void onSwipeUp() { openLyrics(); }
        @Override public void onPageOffset(float offset) {
            Song next = offset == 0 ? null : at(shownIndex() + (offset > 0 ? 1 : -1));
            if (next == null) backdrop.clearPeek();
            else backdrop.setPeek(next.id, art.getCached(next, MINI_ART_PX), Math.abs(offset));
        }
        @Override public void onVerticalProgress(float progress) {
            if (progress <= 0) {
                sourceReady = false;
                if (sceneAnim == null || !sceneAnim.isRunning()) { applyScene(0); setLayers(false); }
                return;
            }
            if (player.getCurrent() == null) return;
            if (!sourceReady) {
                if (player.getCurrent().isExternal()) library.showQueue(); else library.showSource();
                sourceReady = true;
                setLayers(true);
            }
            if (sceneAnim != null) sceneAnim.cancel();
            applyScene(Math.min(1f, progress));
        }
    }

    // =====================================================================================
    // Wave
    // =====================================================================================

    void showPreview() {
        if (menu != null) menu.dismiss();
        while (!panels.isEmpty()) closePanel();
        hidePermissionScreen();
        selectTab(TabBar.PLAYING);
    }

    void selectTab(int which) {
        switch (which) {
            case TabBar.LIBRARY: openLibrary(library::showHome); break;
            case TabBar.PLAYING: library.hideKeyboard(); animateScene(0); break;
            case TabBar.SEARCH: openSearch(); break;
            case TabBar.SOUND: library.hideKeyboard(); openEq(); return;
            case TabBar.HUDDLE:
                library.hideKeyboard();
                getContext().startActivity(new android.content.Intent(getContext(), dev.player.huddle.HuddleActivity.class));
                return;
        }
        tabs.select(which);
    }

    private class NavListener implements NavCardView.Listener {
        @Override public void onMiniTap() { animateScene(0); }
        @Override public void onMiniLongPress() {
            Song s = player.getCurrent();
            if (s != null && !s.isExternal()) library.showSource();
        }
        @Override public void onMiniTrackSelected(int direction) {
            if (direction > 0) player.next(); else player.prev();
        }
        @Override public void onMiniCategory(int direction) {
            if (direction > 0) player.nextCategory(); else player.prevCategory();
        }
        @Override public void onMiniToggle() { player.toggle(); }
        @Override public void onExpandProgress(float p) {
            if (sceneAnim != null) sceneAnim.cancel();
            setLayers(true);
            applyScene(1 - Ease.clamp(p, 0, 1));
        }
        @Override public void onExpandRelease(boolean commit) { animateScene(commit ? 0 : 1); }
    }

    // =====================================================================================
    // Menus
    // =====================================================================================

    private void showTrackMenu(boolean fromLongPress) {
        if (pendingTrack != null) return;
        Song s = player.getCurrent();
        if (s == null) return;
        Rect a = new Rect();
        RectF cr = new RectF();
        cover.getCoverRect(cr);
        int l = cover.getLeft(), t = cover.getTop();
        int right = Math.round(l + cr.right - Ui.dp(10));
        if (fromLongPress) a.set(right - 1, Math.round(t + cr.centerY()), right, Math.round(t + cr.centerY()) + 1);
        else a.set(right - Ui.dpi(40), Math.round(t + cr.bottom - Ui.dp(52)), right, Math.round(t + cr.bottom - Ui.dp(10)));
        Context c = getContext();
        boolean liked = isLiked(s);
        DarkMenu m = new DarkMenu(c).header(s.label(), basicMetaLine(s));
        if (s.isPreview()) m.item(Icons.PLAYLIST, "Return to my queue", player::endPreview);
        else m.item(liked ? Icons.HEART_FILLED : Icons.HEART, liked ? "Unlike" : "Like", this::onLikeTapped);
        // Songs shared from another phone are not in the library: they cannot go in a playlist or be deleted.
        if (!s.isExternal()) {
            m.item(Icons.PLAYLIST, "Add to playlist", () -> addToPlaylist(s));
            m.item(Icons.DELETE, "Delete", () -> deleteSong(s));
        }
        if (!s.isPreview()) m.item(Icons.LYRICS, "Lyrics", this::openLyrics);
        m.item(Icons.SLEEP, "Sleep timer", this::openSleepTimer);
        m.item(Icons.EQ, "Visualizer", viz.isOn() ? "On" : "Off", viz::toggle);
        if (dev.player.huddle.Huddle.get(c).role() == dev.player.huddle.Huddle.JOINED)
            m.item(Icons.PEOPLE, "Play for everyone", () -> dev.player.huddle.Huddle.get(c).shareCurrent());
        showMenu(m, a);
    }

    private void showAppMenu() {
        Rect a = new Rect();
        a.set(getWidth() - Ui.dpi(58), statusTop, getWidth() - Ui.dpi(10), statusTop + Ui.dpi(52));
        long left = sleepTimerRemainingMs();
        DarkMenu m = new DarkMenu(getContext())
                .item(Icons.SLEEP, "Sleep timer", left > 0 ? Math.max(1, left / 60000) + " min" : "Off", this::openSleepTimer)
                .item(Icons.SETTINGS, "Settings", this::openSettings)
                .item(Icons.PEOPLE, "Huddle – listen together", () -> getContext().startActivity(
                        new android.content.Intent(getContext(), dev.player.huddle.HuddleActivity.class)))
                .item(Icons.REFRESH, "Rescan", this::rescan);
        showMenu(m, a);
    }

    private void showMenu(DarkMenu m, Rect anchor) {
        if (menu != null) menu.dismiss();
        menu = m;
        m.setTranslationZ(Ui.dp(20));
        m.show(this, anchor, () -> { if (menu == m) menu = null; updateWindowState(); });
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        updateWindowState();
    }

    // =====================================================================================
    // Small helpers
    // =====================================================================================

    private void hint(String text, int icon) { hint.show(text, icon); }

    private static LinearLayout row(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private static LinearLayout.LayoutParams flexible() { return new LinearLayout.LayoutParams(0, -1, 1); }
    private static LinearLayout.LayoutParams square(int dp) { return new LinearLayout.LayoutParams(Ui.dpi(dp), Ui.dpi(dp)); }

    private ImageView icon(int id, String desc, int size, Runnable click) {
        ImageView view = new ImageView(getContext()) {
            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                super.onSizeChanged(w, h, oldW, oldH);
                int x = Math.max(0, (w - Ui.dpi(size)) / 2);
                int y = Math.max(0, (h - Ui.dpi(size)) / 2);
                setPadding(x, y, x, y);
            }
        };
        if (id != 0) view.setImageResource(id);
        view.setContentDescription(desc);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setAdjustViewBounds(false);
        view.setBackground(Ui.ripple(0, 32));
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private ImageView skip(boolean next) {
        ImageView view = icon(R.drawable.muse_next, next ? "Next" : "Previous", 32, next ? player::next : player::prev);
        view.setScaleX(next ? 1 : -1);
        view.setAlpha(.92f);
        view.setOnLongClickListener(v -> {
            if (next) player.startSeekFastForward(); else player.startSeekRewind();
            return true;
        });
        view.setOnTouchListener((v,e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) player.stopSeek();
            return false;
        });
        return view;
    }

    private SlotButton slot(int icon, String desc, OnClickListener click) {
        SlotButton b = new SlotButton(getContext(), icon);
        b.setContentDescription(desc);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(v);
        });
        if (icon == Icons.SHUFFLE || icon == Icons.REPEAT) buttons.addView(b, flexible());
        return b;
    }

    private static TextView label(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static LinearLayout.LayoutParams wrapLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    /** Stateful playback button with an optional sleep timer countdown. */
    private static final class SlotButton extends LinearLayout {
        private final ImageView icon;
        private final TextView label;
        private int iconType;
        private boolean on;

        SlotButton(Context c, int type) {
            super(c);
            setGravity(Gravity.CENTER);
            setBackground(Ui.ripple(0, 18));
            icon = new ImageView(c);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            addView(icon, new LayoutParams(Ui.dpi(24), Ui.dpi(24)));
            label = new TextView(c);
            label.setTextColor(Ui.TEXT_PRIMARY);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setFontFeatureSettings("tnum");
            label.setVisibility(GONE);
            LayoutParams ll = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            ll.leftMargin = Ui.dpi(4);
            addView(label, ll);
            setIcon(type);
            setOn(false);
            Ui.pressScale(this, 0.9f);
        }

        void setIcon(int type) {
            if (type == iconType && icon.getDrawable() != null) return;
            iconType = type;
            if (type == Icons.SHUFFLE) icon.setImageResource(R.drawable.muse_shuffle);
            else if (type == Icons.REPEAT) icon.setImageResource(R.drawable.muse_repeat);
            else if (type == Icons.HEART) icon.setImageResource(R.drawable.muse_heart);
            else icon.setImageDrawable(Icons.make(getContext(), type, Ui.TEXT_PRIMARY, 24));
        }

        void setOn(boolean v) {
            if (on == v && isActivated() == v && icon.getAlpha() == (v ? 1f : .7f)) return;
            on = v;
            boolean heart = iconType == Icons.HEART || iconType == Icons.HEART_FILLED;
            icon.animate().alpha(v || heart ? 1f : .7f).setDuration(150).start();
            setSelected(v);
            setActivated(v);
        }

        /** Small pop when turned on (the like heart). */
        void pop() {
            icon.animate().cancel();
            icon.setScaleX(0.6f);
            icon.setScaleY(0.6f);
            icon.animate().scaleX(1f).scaleY(1f).setDuration(420)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(4f)).start();
        }

        void setLabel(String s) {
            boolean show = s != null;
            if (show) label.setText(s);
            if (show == (label.getVisibility() == VISIBLE)) return;
            label.setVisibility(show ? VISIBLE : GONE);
            int is = show ? 18 : 24;
            icon.getLayoutParams().width = icon.getLayoutParams().height = Ui.dpi(is);
            icon.requestLayout();
        }

        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.Button.class.getName());
            if (iconType != Icons.SLEEP) {
                info.setCheckable(true);
                info.setChecked(on);
            }
        }
    }

    /** What the cover area shows when nothing can play: an icon, a message and up to two buttons. */
    private static final class EmptyState extends FrameLayout {
        boolean active;
        private final LinearLayout box;
        private final ImageView icon;
        private final TextView title, body, primary, secondary;

        EmptyState(Context c) {
            super(c);
            setVisibility(GONE);
            box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.rounded(0xFF141414, 18.75f));
            box.setPadding(Ui.dpi(24), Ui.dpi(24), Ui.dpi(24), Ui.dpi(24));
            LayoutParams bl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            bl.setMargins(Ui.dpi(8), Ui.dpi(8), Ui.dpi(8), Ui.dpi(8));
            addView(box, bl);
            icon = new ImageView(c);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            icon.setBackground(Ui.rounded(Ui.SURFACE, 40));
            box.addView(icon, new LinearLayout.LayoutParams(Ui.dpi(80), Ui.dpi(80)));
            title = label(c, "", 20, Ui.TEXT_PRIMARY, true);
            title.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tl = wrapLp();
            tl.topMargin = Ui.dpi(18);
            box.addView(title, tl);
            body = label(c, "", 14, Ui.TEXT_SECONDARY, false);
            body.setGravity(Gravity.CENTER);
            body.setLineSpacing(Ui.dp(2), 1f);
            LinearLayout.LayoutParams bdl = wrapLp();
            bdl.topMargin = Ui.dpi(6);
            box.addView(body, bdl);
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rl = wrapLp();
            rl.topMargin = Ui.dpi(20);
            box.addView(row, rl);
            primary = button(c, true);
            secondary = button(c, false);
            row.addView(primary);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(44));
            sl.leftMargin = Ui.dpi(10);
            row.addView(secondary, sl);
        }

        private static TextView button(Context c, boolean main) {
            TextView b = label(c, "", 14, main ? 0xFF000000 : Ui.TEXT_PRIMARY, true);
            b.setGravity(Gravity.CENTER);
            b.setPadding(Ui.dpi(20), 0, Ui.dpi(20), 0);
            b.setBackground(Ui.ripple(main ? 0xFFFFFFFF : Ui.SURFACE_LIGHT, 22));
            b.setLayoutParams(new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(44)));
            Ui.pressScale(b, 0.95f);
            return b;
        }

        void show(int iconType, String t, String b, String p, Runnable pr, String s, Runnable sr) {
            active = true;
            icon.setImageDrawable(Icons.make(getContext(), iconType, Ui.TEXT_SECONDARY, 36));
            title.setText(t);
            body.setText(b);
            body.setVisibility(b == null ? GONE : VISIBLE);
            primary.setText(p);
            primary.setVisibility(p == null ? GONE : VISIBLE);
            primary.setOnClickListener(pr == null ? null : v -> pr.run());
            secondary.setText(s);
            secondary.setVisibility(s == null ? GONE : VISIBLE);
            secondary.setOnClickListener(sr == null ? null : v -> sr.run());
            boolean small = getHeight() > 0 && getHeight() < Ui.dpi(260);
            icon.setVisibility(small ? GONE : VISIBLE);
        }

        void hide() {
            active = false;
            setVisibility(GONE);
        }
    }
}
