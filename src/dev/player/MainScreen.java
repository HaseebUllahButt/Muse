package dev.player;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import dev.player.audio.ColorExtractor;
import dev.player.audio.WaveformExtractor;
import dev.player.library.Album;
import dev.player.library.ArtLoader;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.playback.Player;
import dev.player.ui.BlurBackgroundView;
import dev.player.ui.CoverPagerView;
import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.NavCardView;
import dev.player.ui.Ui;
import dev.player.ui.WaveBlockView;

/**
 * The whole app UI in one container: blurred background, player scene, library scene and the
 * floating nav card. scene 0 = player, 1 = library.
 */
public class MainScreen extends FrameLayout implements Player.Listener {
    private static final int BG_ART_PX = 256, MINI_ART_PX = 144;
    private static final int[] REPEAT_ICONS = {Icons.REPEAT, Icons.REPEAT, Icons.REPEAT_ONE};

    private final Player player = Player.get();
    private final ArtLoader art;
    private final WaveformExtractor waves;
    private final ColorExtractor colors = new ColorExtractor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final BlurBackgroundView blur;
    private final View libraryShade;
    private final LinearLayout playerLayer;
    private final CoverPagerView cover;
    private final ImageView shuffleBtn, repeatBtn;
    private final TextView counter, meta;
    private final WaveBlockView wave;
    private final LibraryPages library;
    private final NavCardView nav;

    private float scene;
    private ValueAnimator sceneAnim, playStateAnim;
    private boolean swipeChange; // the next onTrackChanged came from a swipe, the pager already moved
    private long trackChangedAt;
    private int statusTop, navBottom;

    public MainScreen(Context c) {
        super(c);
        Ui.init(c);
        art = ArtLoader.get(c);
        waves = new WaveformExtractor(c);
        setBackgroundColor(0xFF000000);

        blur = new BlurBackgroundView(c);
        addView(blur, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        libraryShade = new View(c);
        libraryShade.setBackgroundColor(0xE6000000);
        libraryShade.setAlpha(0f);
        addView(libraryShade, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // ---- player scene ----
        playerLayer = new LinearLayout(c);
        playerLayer.setOrientation(LinearLayout.VERTICAL);
        playerLayer.setClipChildren(false);
        playerLayer.setClipToPadding(false);
        addView(playerLayer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        cover = new CoverPagerView(c);
        cover.setSource(new CoverSource());
        cover.setListener(new CoverListener());
        playerLayer.addView(cover, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout buttons = new LinearLayout(c);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(Ui.dpi(8), 0, Ui.dpi(8), 0);
        shuffleBtn = slot(buttons, Icons.SHUFFLE, v -> player.setShuffle(!player.getShuffle()));
        repeatBtn = slot(buttons, Icons.REPEAT, v -> player.cycleRepeat());
        slot(buttons, Icons.QUEUE, v -> openQueue());
        slot(buttons, Icons.MORE, this::showTrackMenu);
        playerLayer.addView(buttons, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(36)));

        counter = pillText(c, 12);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        clp.topMargin = Ui.dpi(4);
        playerLayer.addView(counter, clp);

        wave = new WaveBlockView(c);
        wave.setListener(new WaveListener());
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
        wlp.bottomMargin = Ui.dpi(24);
        playerLayer.addView(wave, wlp);

        meta = pillText(c, 10);
        meta.setAllCaps(true);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        mlp.gravity = Gravity.CENTER_HORIZONTAL;
        mlp.bottomMargin = Ui.dpi(4);
        playerLayer.addView(meta, mlp);

        // ---- library scene ----
        library = new LibraryPages(c);
        library.setVisibility(GONE);
        library.showHome();
        addView(library, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // ---- nav card ----
        nav = new NavCardView(c);
        nav.setSource(new CoverSource());
        nav.setListener(new NavListener());
        addView(nav, NavCardView.layoutParams(0));

        setOnApplyWindowInsetsListener((v, in) -> {
            statusTop = in.getInsets(WindowInsets.Type.statusBars()).top;
            navBottom = in.getInsets(WindowInsets.Type.navigationBars()).bottom;
            applyInsets();
            return WindowInsets.CONSUMED;
        });

        player.addListener(this);
        Library.get().addListener(this::onLibraryLoaded);
        applyScene(0);
        onTrackChanged(player.getCurrent(), 0);
        onShuffleRepeatChanged();
        setPlayState(player.isPlaying(), false);
        handler.post(tick);
    }

    /** Stops timers and listeners; call from Activity.onDestroy. */
    public void release() {
        handler.removeCallbacksAndMessages(null);
        player.removeListener(this);
        waves.shutdown();
        colors.shutdown();
    }

    /** Handles the system back button; returns false when the app should close. */
    public boolean onBack() {
        if (scene > 0.5f) {
            if (!library.back()) animateScene(0);
            return true;
        }
        return false;
    }

    private void applyInsets() {
        playerLayer.setPadding(0, statusTop, 0, Ui.dpi(58 + 8) + navBottom);
        removeView(nav);
        addView(nav, NavCardView.layoutParams(navBottom));
        library.setInsets(statusTop, navBottom, Ui.dpi(100 + 8));
        nav.setExpandDistance(getHeight() > 0 ? getHeight() / 2 : Ui.dpi(400));
    }

    private void onLibraryLoaded() {
        library.refresh();
        cover.notifyChanged();
        if (player.getCurrent() != null) onTrackChanged(player.getCurrent(), 0);
    }

    // ---------------- scenes ----------------

    private void applyScene(float t) {
        scene = t;
        float inv = 1 - t;
        playerLayer.setAlpha(Ease.clamp(1 - t * 1.6f, 0, 1));
        playerLayer.setScaleX(1 - 0.08f * t);
        playerLayer.setScaleY(1 - 0.08f * t);
        playerLayer.setTranslationY(-Ui.dp(40) * t);
        playerLayer.setVisibility(t >= 1f ? INVISIBLE : VISIBLE);
        library.setVisibility(t <= 0f ? GONE : VISIBLE);
        library.setAlpha(Ease.clamp(t * 1.4f - 0.2f, 0, 1));
        library.setTranslationY(Ui.dp(60) * inv);
        libraryShade.setAlpha(t);
        nav.setMiniVisible(t);
    }

    /** Animates to the player (0) or the library (1): 500 ms in to the player, 250 ms out. */
    private void animateScene(float target) {
        if (sceneAnim != null) sceneAnim.cancel();
        if (scene == target) { applyScene(target); return; }
        sceneAnim = ValueAnimator.ofFloat(scene, target);
        sceneAnim.setDuration(target == 0 ? 500 : 250);
        sceneAnim.setInterpolator(Ease.DECEL2);
        sceneAnim.addUpdateListener(a -> applyScene((float) a.getAnimatedValue()));
        sceneAnim.start();
    }

    private void openQueue() { openLibrary(library::showQueue); }

    private void openLibrary(Runnable prepare) {
        if (prepare != null) prepare.run();
        animateScene(1);
    }

    // ---------------- player events ----------------

    @Override public void onTrackChanged(Song song, int direction) {
        trackChangedAt = System.currentTimeMillis();
        if (swipeChange) cover.notifyChanged();
        else if (direction == 0) cover.notifyChanged();
        else cover.animateToIndex(player.getIndex());
        swipeChange = false;
        library.setNowPlaying(song);

        if (song == null) {
            nav.setTrack("", "", null);
            counter.setText("");
            meta.setText("");
            blur.setArt(null, null, false);
            wave.setWave(null);
            return;
        }
        List<Song> q = player.getQueue();
        counter.setText((player.getIndex() + 1) + " / " + q.size());
        meta.setText(metaText(song));

        Bitmap mini = art.getCached(song, MINI_ART_PX);
        nav.setTrack(song.title, song.artist, mini);
        if (mini == null) art.load(song, MINI_ART_PX, b -> {
            if (song == player.getCurrent()) nav.setTrack(song.title, song.artist, b);
        });

        final long key = song.id;
        art.load(song, BG_ART_PX, b -> {
            if (song != player.getCurrent()) return;
            boolean late = System.currentTimeMillis() - trackChangedAt > 500;
            blur.setArt(key, b, late);
            if (b != null) colors.request(String.valueOf(key), b, (id, cs) -> {
                if (song == player.getCurrent()) wave.setAccent((cs.accent & 0x00FFFFFF) | 0x99000000);
            });
            else wave.setAccent(0);
        });

        wave.setWave(null);
        waves.request(song.uri(), 100, (src, h) -> {
            if (song == player.getCurrent()) wave.setWave(h);
        });
        wave.setPosition(player.getPosition(), player.getDuration(), player.isPlaying());
    }

    @Override public void onPlayStateChanged(boolean playing) { setPlayState(playing, true); }

    @Override public void onQueueChanged() {
        cover.notifyChanged();
        Song s = player.getCurrent();
        if (s != null) counter.setText((player.getIndex() + 1) + " / " + player.getQueue().size());
    }

    @Override public void onShuffleRepeatChanged() {
        shuffleBtn.setAlpha(player.getShuffle() ? 1f : 0.4f);
        int r = player.getRepeat();
        repeatBtn.setImageDrawable(Icons.make(getContext(), REPEAT_ICONS[Math.max(0, Math.min(2, r))], Ui.TEXT_PRIMARY, 24));
        repeatBtn.setAlpha(r == 0 ? 0.4f : 1f);
        cover.notifyChanged();
    }

    private void setPlayState(boolean playing, boolean animate) {
        cover.setPlaying(playing, animate);
        wave.setPlaying(playing, animate);
        nav.setPlaying(playing);
        float to = playing ? 1f : 0f;
        if (playStateAnim != null) playStateAnim.cancel();
        if (!animate) { applyPlayFraction(to); return; }
        float from = counter.getAlpha() <= 0.75f ? 0f : (counter.getAlpha() - 0.75f) / 0.25f;
        playStateAnim = ValueAnimator.ofFloat(from, to);
        playStateAnim.setDuration(320);
        playStateAnim.setInterpolator(Ease.DECEL2);
        playStateAnim.addUpdateListener(a -> applyPlayFraction((float) a.getAnimatedValue()));
        playStateAnim.start();
    }

    private void applyPlayFraction(float f) {
        float alpha = 0.75f + 0.25f * f, scale = 0.95f + 0.05f * f;
        for (View v : new View[] {counter, meta}) {
            if (wave.isSeeking() && v == meta) continue;
            v.setAlpha(alpha);
            v.setScaleX(scale);
            v.setScaleY(scale);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player.getCurrent() != null && !wave.isSeeking())
                wave.setPosition(player.getPosition(), player.getDuration(), player.isPlaying());
            handler.postDelayed(this, player.isPlaying() ? 200 : 600);
        }
    };

    // ---------------- cover ----------------

    /** Data for the cover pager and the mini player: the current queue. */
    private class CoverSource implements CoverPagerView.Source, NavCardView.Source {
        @Override public int count() { return player.getQueue().size(); }
        @Override public int current() { return Math.max(0, player.getIndex()); }
        @Override public String title(int i) { Song s = at(i); return s == null ? "" : s.title; }
        @Override public String subtitle(int i) { Song s = at(i); return s == null ? "" : s.artist; }
        @Override public void loadArt(int i, int sizePx, Consumer<Bitmap> cb) {
            Song s = at(i);
            if (s == null) { cb.accept(null); return; }
            art.load(s, sizePx, cb::accept);
        }
        @Override public String categoryName(int direction) { return MainScreen.this.categoryName(direction); }
        @Override public boolean hasLyrics() { return false; }
    }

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
            Song s = at(index);
            if (s != null) {
                Bitmap b = art.getCached(s, BG_ART_PX);
                if (b != null) blur.setArt(s.id, b, false);
            }
            swipeChange = true;
            player.playAt(index);
        }
        @Override public void onCategory(int direction) {
            if (direction > 0) player.nextCategory(); else player.prevCategory();
        }
        @Override public void onTap() { openLibrary(library::showSource); }
        @Override public void onLongPress() { showTrackMenu(cover); }
        @Override public void onSwipeDown() { sourceReady = false; animateScene(1); }
        @Override public void onSwipeUp() { }
        @Override public void onPageOffset(float offset) {
            if (offset == 0) { blur.clearPeek(); return; }
            int dir = offset > 0 ? 1 : -1;
            Song s = at(player.getIndex() + dir);
            if (s == null) { blur.clearPeek(); return; }
            blur.setPeek(s.id, art.getCached(s, BG_ART_PX), Math.min(1f, Math.abs(offset)));
        }
        @Override public void onVerticalProgress(float progress) {
            if (progress <= 0) {
                sourceReady = false;
                if (sceneAnim == null || !sceneAnim.isRunning()) applyScene(0);
                return;
            }
            if (!sourceReady) { library.showSource(); sourceReady = true; }
            if (sceneAnim != null) sceneAnim.cancel();
            applyScene(Math.min(1f, progress));
        }
    }

    // ---------------- wave ----------------

    private class WaveListener implements WaveBlockView.Listener {
        @Override public void onToggle() { player.toggle(); }
        @Override public void onStop() { player.pause(); player.seekTo(0); }
        @Override public void onRestart() { player.seekTo(0); }
        @Override public void onSeek(long ms) { player.seekTo((int) ms); }
        @Override public void onSeekingChanged(boolean seeking) {
            meta.animate().alpha(seeking ? 0.45f : (player.isPlaying() ? 1f : 0.75f))
                    .scaleX(seeking ? 0.85f : 1f).scaleY(seeking ? 0.85f : 1f)
                    .setDuration(250).setInterpolator(Ease.DECEL1).start();
        }
    }

    // ---------------- nav card ----------------

    private class NavListener implements NavCardView.Listener {
        @Override public void onNavButton(int which) {
            switch (which) {
                case NavCardView.NAV_LIBRARY:
                    if (scene > 0.5f) animateScene(0); else openLibrary(library::showHome);
                    break;
                case NavCardView.NAV_EQ: toast("Equalizer comes in version 2"); break;
                case NavCardView.NAV_SEARCH: toast("Search comes in version 2"); break;
                default: showAppMenu(nav);
            }
        }
        @Override public void onMiniTap() { animateScene(0); }
        @Override public void onMiniLongPress() { library.showSource(); }
        @Override public void onMiniTrackSelected(int direction) {
            if (direction > 0) player.next(); else player.prev();
        }
        @Override public void onMiniCategory(int direction) {
            if (direction > 0) player.nextCategory(); else player.prevCategory();
        }
        @Override public void onMiniToggle() { player.toggle(); }
        @Override public void onExpandProgress(float p) {
            if (sceneAnim != null) sceneAnim.cancel();
            applyScene(1 - Ease.clamp(p, 0, 1));
        }
        @Override public void onExpandRelease(boolean commit) { animateScene(commit ? 0 : 1); }
    }

    // ---------------- menus ----------------

    private void showTrackMenu(View anchor) {
        Song s = player.getCurrent();
        if (s == null) return;
        PopupMenu m = new PopupMenu(getContext(), anchor, Gravity.END);
        m.getMenu().add(0, 1, 0, "Go to album");
        m.getMenu().add(0, 2, 0, "Go to folder");
        m.getMenu().add(0, 3, 0, "Song info");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: openLibrary(() -> library.showAlbumOf(s)); break;
                case 2: openLibrary(() -> library.showFolderOf(s)); break;
                default: toast(s.title + "\n" + s.artist + " · " + s.album + "\n" + s.path);
            }
            return true;
        });
        m.show();
    }

    private void showAppMenu(View anchor) {
        PopupMenu m = new PopupMenu(getContext(), anchor, Gravity.END);
        m.getMenu().add(0, 1, 0, "Rescan music");
        m.getMenu().add(0, 2, 0, player.isDebugMute() ? "Turn sound on (test mode is on)" : "Silent test mode");
        m.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 2) {
                player.setDebugMute(!player.isDebugMute());
                toast(player.isDebugMute() ? "Sound off" : "Sound on");
            } else {
                Library.get().reload(getContext(), () -> toast(Library.get().songs().size() + " songs"));
            }
            return true;
        });
        m.show();
    }

    // ---------------- small helpers ----------------

    private ImageView slot(LinearLayout row, int icon, OnClickListener click) {
        ImageView b = new ImageView(getContext());
        b.setImageDrawable(Icons.make(getContext(), icon, Ui.TEXT_PRIMARY, 24));
        b.setScaleType(ImageView.ScaleType.CENTER);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(18));
        mask.setColor(0xFFFFFFFF);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, mask));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(68), Ui.dpi(36));
        lp.leftMargin = lp.rightMargin = Ui.dpi(4);
        row.addView(b, lp);
        return b;
    }

    private static TextView pillText(Context c, float sizeDp) {
        TextView t = new TextView(c);
        t.setTextColor(Ui.TEXT_PRIMARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        t.setPadding(Ui.dpi(10), Ui.dpi(2), Ui.dpi(10), Ui.dpi(2));
        t.setLineSpacing(Ui.dp(1.75f), 1f);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(24));
        bg.setColor(0x40000000);
        t.setBackground(bg);
        return t;
    }

    private static String metaText(Song s) {
        int dot = s.path.lastIndexOf('.');
        String ext = dot >= 0 && dot < s.path.length() - 1 ? s.path.substring(dot + 1).toUpperCase(Locale.ROOT) : "";
        StringBuilder b = new StringBuilder(ext);
        if (s.year > 0) b.append(b.length() > 0 ? "  ·  " : "").append(s.year);
        if (!s.genre.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(s.genre);
        return b.toString();
    }

    private void toast(String msg) { Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show(); }
}
