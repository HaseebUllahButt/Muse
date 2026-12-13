package dev.player;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.player.library.ArtLoader;
import dev.player.library.Folder;
import dev.player.library.FolderNode;
import dev.player.library.Library;
import dev.player.library.MixBuilder;
import dev.player.library.MusicFolders;
import dev.player.library.Song;
import dev.player.library.Sort;
import dev.player.library.Stats;
import dev.player.playback.Player;
import dev.player.playlists.Playlist;
import dev.player.playlists.PlaylistStore;
import dev.player.search.RecentSearches;
import dev.player.search.Search;
import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.LibHomeHeader;
import dev.player.ui.LibEmptyView;
import dev.player.ui.LibIcons;
import dev.player.ui.LibPageHeader;
import dev.player.ui.LibSheet;
import dev.player.ui.LibTopBar;
import dev.player.ui.LibraryListView;
import dev.player.ui.LibraryListView.Row;
import dev.player.ui.PageTransitions;
import dev.player.ui.Palette;
import dev.player.ui.Ui;

/**
 * The library: a stack of pages with zoom transitions between them. Home, All songs, Recently added, Liked songs,
 * Folders, Most played, Recently played, Playlists (with suggested mixes), Queue, Search and Music folders. Every
 * row has a long-press menu.
 */
public class LibraryPages extends FrameLayout implements Player.Listener {

    // page kinds
    private static final int HOME = 0, ALL_SONGS = 1, RECENT = 2, LIKED = 3, MOST = 4, RECENT_PLAYED = 5, FOLDER = 6,
            PLAYLISTS = 7, PLAYLIST = 8, MIX = 10, QUEUE = 11, SEARCH = 12, SETTINGS = 13, ADHOC = 14, SHARED = 15;

    private static final int ART_PX = 256;

    /** One row and what it stands for. */
    private static final class Item {
        Row row;
        Song song;
        FolderNode folder;
        Playlist playlist;
        MixBuilder.Mix mix;
        String recent;
        Runnable click;
        int songIndex = -1, queueIndex = -1, listIndex = -1;

        boolean selectable() { return song != null || folder != null || playlist != null || mix != null; }
    }

    /** One page of the stack. */
    private final class Page {
        final int kind;
        final String key;
        final LibraryListView list;
        View view;
        LibPageHeader header;
        LibHomeHeader home;
        EditText field;
        TextView heading, songCount;
        ImageView shuffle;
        String title = "";
        final ArrayList<Item> items = new ArrayList<>();
        final ArrayList<Song> songs = new ArrayList<>();
        /** ADHOC pages: their fixed songs. */
        List<Song> fixed;
        int category = Player.CATEGORY_ALBUM;

        Page(int kind, String key) {
            this.kind = kind;
            this.key = key;
            list = makeList();
            view = list;
        }
    }

    private final ArrayList<Page> stack = new ArrayList<>();
    private final FrameLayout host;
    private final ArtLoader art;
    private final LibraryActions actions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RecentSearches recents;
    private int topInset, bottomInset, bottomReserve = Ui.dpi(108);
    private boolean animating;
    private int libVersion = -1;

    /** Songs of the last ADHOC source (search results, a list given by showSourceFor). */
    private static List<Song> adhocSource;
    private static String adhocTitle;

    private final Runnable onLibrary = this::refresh;
    private final Runnable onPlaylists = () -> rebuild(PLAYLISTS, PLAYLIST, SHARED, HOME, SEARCH);
    private final Runnable onStats = () -> rebuild(LIKED, PLAYLISTS, MIX, HOME);
    private final Runnable queueRebuild = () -> rebuild(QUEUE, HOME);
    public LibraryPages(Context c) {
        super(c);
        Ui.init(c);
        art = ArtLoader.get(c);
        recents = new RecentSearches(c);
        host = new FrameLayout(c);
        addView(host, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        actions = new LibraryActions(this);
    }

    LibraryActions actions() { return actions; }

    // =====================================================================================
    // Public API (MainScreen / MainActivity)
    // =====================================================================================
    /** Sets the status bar and nav bar space and the space kept clear for the nav card. */
    public void setInsets(int top, int bottom, int reserve) {
        topInset = top; bottomInset = bottom; bottomReserve = reserve;
        for (Page p : stack) applyInsets(p);
    }

    /** Distance from the screen bottom for the Undo bar: just above the nav card. */
    int undoOffset() { return bottomInset + bottomReserve + Ui.dpi(8); }

    /** Shows the home page with no animation. */
    public void showHome() {
        hideKeyboard();
        Page old = stack.isEmpty() ? null : stack.get(0);
        if (old != null && old.kind == HOME && !animating && libVersion == Library.get().version()) {
            // Reuse the home page (it rebuilds itself when its data changes): no rebuild, and no layout at all
            // when it is already the only page.
            if (stack.size() == 1 && host.getChildCount() == 1 && host.getChildAt(0) == old.view) return;
            host.removeAllViews();
            stack.clear();
            stack.add(old);
            host.addView(old.view);
            configureBar(old);
            return;
        }
        host.removeAllViews();
        stack.clear();
        Page home = newPage(HOME, null);
        stack.add(home);
        host.addView(home.view);
        configureBar(home);
    }

    /**
     * Opens the list the current song is playing from (the cover tap and swipe-down call this). Falls back to the
     * queue when the source is not known.
     */
    public void showSource() {
        Song cur = Player.get().getCurrent();
        if (cur == null) { showHome(); return; }
        SharedPreferences sp = prefs();
        int kind = sp.getInt("src_kind", -1);
        String key = sp.getString("src_key", null);
        if (keepSourcePage(kind, key, cur)) return;
        if (kind == FOLDER && !cur.isExternal() && Library.get().folderOf(cur) != null) { showFolderOf(cur); return; }
        if (kind == ADHOC && adhocSource != null && indexOf(adhocSource, cur) >= 0) {
            showSourceFor(adhocSource, adhocTitle);
            return;
        }
        if (kind >= 0 && kind != ADHOC && kind != FOLDER && kind != QUEUE) {
            showHome();
            Page p = newPage(kind, key);
            if (indexOf(p.songs, cur) >= 0) {
                if (kind == SHARED && key != null) showOnTop(newPage(SHARED, null), null);
                if (kind == PLAYLIST || kind == MIX) showOnTop(newPage(PLAYLISTS, null), null);
                showOnTop(p, cur);
                return;
            }
        }
        showQueue();
    }

    /**
     * The source list is already the top page: keep it (no rebuild, so opening the library costs no layout) and only
     * bring the current song into view.
     */
    private boolean keepSourcePage(int kind, String key, Song cur) {
        Page top = top();
        if (top == null || animating || stack.size() < 2) return false;
        boolean same;
        if (kind == FOLDER) same = top.kind == FOLDER && !cur.isExternal() && cur.folder.equals(top.key);
        else if (kind == ADHOC) same = top.kind == ADHOC && top.fixed != null && top.fixed == adhocSource;
        else same = kind >= 0 && kind != QUEUE && top.kind == kind && java.util.Objects.equals(top.key, key);
        if (!same) return false;
        int i = indexOf(top.songs, cur);
        if (i < 0) return false;
        hideKeyboard();
        for (Item x : top.items) {
            if (x.songIndex == i) {
                int row = top.items.indexOf(x);
                if (!top.list.isRowFullyVisible(row)) top.list.scrollToRowCentered(row);
                break;
            }
        }
        return true;
    }

    /** Opens a plain list of songs (for example the list a song is playing from), scrolled to the current song. */
    public void showSourceFor(List<Song> songs, String title) {
        if (songs == null) { showQueue(); return; }
        adhocSource = new ArrayList<>(songs);
        adhocTitle = title == null || title.isEmpty() ? "Now playing" : title;
        showHome();
        Page p = new Page(ADHOC, null);
        p.fixed = adhocSource;
        p.title = adhocTitle;
        build(p);
        showOnTop(p, Player.get().getCurrent());
    }

    /** Opens the songs of s's album as a plain list (there is no album page). */
    public void showAlbumOf(Song s) {
        if (s == null) return;
        dev.player.library.Album a = s.isExternal() ? null : Library.get().albumOf(s);
        if (a == null) { showSource(); return; }
        showSourceFor(a.songs, a.title);
    }

    /** Opens the folder of s inside the folder tree (back walks up the folders), with no animation. */
    public void showFolderOf(Song s) {
        FolderNode n = s == null || s.isExternal() ? null : Library.get().folderNode(s.folder);
        if (n == null) { showSource(); return; }
        showHome();
        FolderNode root = Library.get().folderRoot();
        ArrayList<FolderNode> chain = new ArrayList<>();
        for (FolderNode x = n; x != null && x != root; x = x.parent) chain.add(0, x);
        showOnTop(newPage(FOLDER, null), null);
        for (FolderNode x : chain) showOnTop(newPage(FOLDER, x.path), x == n ? s : null);
    }

    /** Opens the play queue on top of the home page, with no animation, scrolled to the current song. */
    public void showQueue() {
        showHome();
        Page p = newPage(QUEUE, null);
        showOnTop(p, null);
        scrollQueueToCurrent(p);
    }

    /** Opens search with the keyboard up: pushed with the zoom when the library is on screen, else at once. */
    public void showSearch() {
        Page top = top();
        if (top != null && top.kind == SEARCH) { focusSearch(top, 0); return; }
        Page p = newPage(SEARCH, null);
        if (isShown() && top != null && getAlpha() > 0.5f) {
            push(p);
        } else {
            showHome();
            showOnTop(p, null);
            focusSearch(p, 300);
        }
    }

    /** Opens the long-press menu for a song (for example from the player's cover). */
    public void showSongMenu(Song s) {
        if (s == null) return;
        Item it = new Item();
        it.song = s;
        songMenu(null, it);
    }

    /** Shows the playlist picker for a song (from the player's menu). */
    public void addToPlaylist(Song s) {
        if (s != null) actions.addToPlaylist(Collections.singletonList(s));
    }

    /** Deletes a song's file at once with a 4 s Undo bar (from the player's menu). */
    public void deleteSong(Song s) {
        if (s != null) actions.delete(Collections.singletonList(s));
    }

    /** Goes back one page (or leaves select mode); returns false when already on the home page. */
    public boolean back() {
        if (stack.size() <= 1) return false;
        if (animating) return true;
        hideKeyboard();
        Page from = stack.remove(stack.size() - 1);
        Page to = stack.get(stack.size() - 1);
        animating = true;
        PageTransitions.back(host, from.view, to.view, () -> animating = false);
        return true;
    }

    /** Marks the playing song in every open list. */
    public void setNowPlaying(Song s) {
        for (Page p : stack) applyNowPlaying(p, s);
    }

    /** Rebuilds the pages after the library (re)loads. */
    public void refresh() {
        Library lib = Library.get();
        if (lib.version() == libVersion && !stack.isEmpty()) return;
        libVersion = lib.version();
        if (stack.isEmpty()) { showHome(); return; }
        for (Page p : stack) build(p);
    }

    /** Hook for MainActivity.onActivityResult (delete prompt, M3U import and export). True if it was ours. */
    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        return LibraryActions.onActivityResult(requestCode, resultCode, data);
    }

    // =====================================================================================
    // Swipe left-to-right to go back (anywhere on the page; vertical scrolls keep working)
    // =====================================================================================

    /** The home page's back swipe drives the scene change to the player. */
    public interface BackToPlayer {
        /** Finger progress 0..1. */
        void onBackProgress(float p);
        /** Released: commit = go to the player, else stay in the library. */
        void onBackRelease(boolean commit);
    }

    private BackToPlayer backToPlayer;
    private final int swipeSlop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private android.view.VelocityTracker backVt;
    private float backDownX, backDownY, backStartX;
    private int backMode; // 0 deciding, 1 page drag, 2 home -> player drag, -1 not ours
    private PageTransitions.BackDrag backDrag;
    private Page backFrom;

    /** Sets who handles the back swipe on the home page (returns to the player). */
    public void setBackToPlayer(BackToPlayer b) { backToPlayer = b; }

    @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                backDownX = e.getX();
                backDownY = e.getY();
                backMode = animating || stack.isEmpty() ? -1 : 0;
                Page top = top();
                // queue rows swipe sideways to be removed: there the back swipe starts from the left edge only
                if (top != null && top.kind == QUEUE && backDownX > Ui.dp(40)) backMode = -1;
                if (backVt == null) backVt = android.view.VelocityTracker.obtain(); else backVt.clear();
                backVt.addMovement(e);
                return false;
            case android.view.MotionEvent.ACTION_MOVE: {
                if (backVt != null) backVt.addMovement(e);
                if (backMode != 0) return backMode > 0;
                float dx = e.getX() - backDownX, dy = e.getY() - backDownY;
                if (Math.abs(dy) > swipeSlop && Math.abs(dy) >= Math.abs(dx)) { backMode = -1; return false; }
                if (dx > swipeSlop && dx > 2f * Math.abs(dy)) {
                    if (stack.size() > 1) startBackDrag();
                    else if (backToPlayer != null) backMode = 2;
                    else { backMode = -1; return false; }
                    backStartX = e.getX();
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(android.view.MotionEvent e) {
        if (backMode != 1 && backMode != 2) return super.onTouchEvent(e);
        if (backVt != null) backVt.addMovement(e);
        float w = Math.max(1, getWidth());
        float p = Ease.clamp((e.getX() - backStartX) / w, 0f, 1f);
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_MOVE:
                if (backMode == 1 && backDrag != null) backDrag.setProgress(p);
                else if (backMode == 2) backToPlayer.onBackProgress(p);
                return true;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
                float vx = 0f;
                if (backVt != null && e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    backVt.computeCurrentVelocity(1000);
                    vx = backVt.getXVelocity();
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) vx = -1e6f; // cancel
                if (backMode == 1 && backDrag != null) {
                    PageTransitions.BackDrag d = backDrag;
                    Page from = backFrom;
                    backDrag = null;
                    backFrom = null;
                    d.release(vx, committed -> {
                        animating = false;
                        if (!committed) {
                            stack.add(from);
                            configureBar(from);
                        }
                    });
                } else if (backMode == 2) {
                    backToPlayer.onBackRelease(PageTransitions.shouldCommit(p, vx));
                }
                backMode = -1;
                return true;
            }
            default:
                return true;
        }
    }

    private void startBackDrag() {
        hideKeyboard();
        backFrom = stack.remove(stack.size() - 1);
        Page to = stack.get(stack.size() - 1);
        configureBar(to);
        animating = true;
        backDrag = PageTransitions.beginBack(host, backFrom.view, to.view);
        backMode = 1;
    }

    // =====================================================================================
    // Listeners
    // =====================================================================================

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Player.get().addListener(this);
        Library.get().addListener(onLibrary);
        PlaylistStore.get(getContext()).addListener(onPlaylists);
        Stats.get(getContext()).addListener(onStats);
        if (stack.isEmpty()) showHome();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        Player.get().removeListener(this);
        Library.get().removeListener(onLibrary);
        PlaylistStore.get(getContext()).removeListener(onPlaylists);
        Stats.get(getContext()).removeListener(onStats);
        main.removeCallbacksAndMessages(null);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        // back from the system settings screen with the permission granted: scan now
        if (focus && Library.hasPermission(getContext()) && !Library.get().isLoading()) Library.get().load(getContext(), null);
    }

    @Override public void onTrackChanged(Song song, int direction) { setNowPlaying(song); }

    @Override public void onQueueChanged() {
        main.removeCallbacks(queueRebuild);
        main.post(queueRebuild);
    }

    private void rebuild(int... kinds) {
        for (Page p : stack) for (int k : kinds) if (p.kind == k) { build(p); break; }
    }

    // =====================================================================================
    // Page plumbing
    // =====================================================================================

    private Page top() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }

    void applyPalette(Palette colors) {
        for (Page page : stack) {
            page.list.applyPalette(colors);
            if (page.field != null) ((ViewGroup) page.view).getChildAt(1).setBackgroundColor(colors.background);
        }
    }

    private Page newPage(int kind, String key) {
        Page p = new Page(kind, key);
        if (kind == SEARCH || kind == ALL_SONGS || kind == RECENT || kind == LIKED
                || kind == RECENT_PLAYED || kind == MOST || (kind == SHARED && key != null)) makeSearchView(p);
        build(p);
        return p;
    }

    private LibraryListView makeList() {
        LibraryListView v = new LibraryListView(getContext());
        v.setArtLoader(art);
        v.setInsets(topInset, bottomInset);
        v.setBottomReserve(bottomReserve);
        v.setOnRowPressed(pos -> {
            Page p = pageOf(v);
            if (songPressed != null && p != null && pos < p.items.size() && p.items.get(pos).song != null)
                songPressed.accept(p.items.get(pos).song);
        });
        v.setListener(new LibraryListView.Listener() {
            @Override public void onRowClick(int pos, Row row) { onClick(pageOf(v), pos); }
            @Override public void onRowLongClick(int pos, Row row) { onLongClick(pageOf(v), pos); }
        });
        return v;
    }

    private void applyInsets(Page p) {
        p.list.setInsets(topInset, bottomInset);
        p.list.setBottomReserve(bottomReserve);
        if (p.field != null) {
            View bar = ((ViewGroup) p.view).getChildAt(1);
            bar.setPadding(bar.getPaddingLeft(), topInset + Ui.dpi(8), bar.getPaddingRight(), bar.getPaddingBottom());
        }
    }

    private Page pageOf(LibraryListView v) {
        for (Page p : stack) if (p.list == v) return p;
        return null;
    }

    private void showOnTop(Page page, Song scrollTo) {
        host.removeAllViews();
        stack.add(page);
        host.addView(page.view);
        configureBar(page);
        int i = scrollTo == null ? -1 : indexOf(page.songs, scrollTo);
        if (i >= 0) {
            Item it = null;
            for (Item x : page.items) if (x.songIndex == i) { it = x; break; }
            if (it != null) page.list.scrollToRowCentered(page.items.indexOf(it));
        }
    }

    private void push(Page page) {
        if (animating) return;
        Page from = top();
        if (from == null) { showOnTop(page, null); return; }
        hideKeyboard();
        stack.add(page);
        configureBar(page);
        animating = true;
        PageTransitions.forward(host, from.view, page.view, () -> {
            animating = false;
            if (page.kind == SEARCH) focusSearch(page, 0);
        });
    }

    /** Swaps the top page for another one (zoom forward), e.g. a saved mix becoming a playlist. */
    private void replaceTop(Page page) {
        if (animating || stack.isEmpty()) return;
        Page from = stack.remove(stack.size() - 1);
        stack.add(page);
        configureBar(page);
        animating = true;
        PageTransitions.forward(host, from.view, page.view, () -> animating = false);
    }

    void openPlaylist(Playlist p) {
        Page top = top();
        if (top == null || top.kind != PLAYLISTS) push(newPage(PLAYLISTS, null));
        main.postDelayed(() -> push(newPage(PLAYLIST, String.valueOf(p.id))), animating ? PageTransitions.DURATION + 30 : 0);
    }

    // =====================================================================================
    // Top bar and select mode
    // =====================================================================================
    private void configureBar(Page p) {
        LibTopBar bar = p.list.getTopBar();
        bar.clearActions();
        bar.setTitle(p.title);
        boolean root = !stack.isEmpty() && stack.get(0) == p;
        bar.setBack(Icons.BACK, root ? null : this::back);
        if (p.kind == SHARED && p.key == null && !p.songs.isEmpty())
            bar.addAction(Icons.PLAY, "Play all", () -> playFrom(p, 0));
        if (p.kind == PLAYLIST) {
            Playlist pl = playlistOf(p);
            if (pl != null) bar.addAction(Icons.MORE, "More", () -> playlistMenu(pl, true));
        }
    }

    // =====================================================================================
    // Taps and menus
    // =====================================================================================
    private void onClick(Page p, int pos) {
        if (p == null || pos < 0 || pos >= p.items.size()) return;
        Item it = p.items.get(pos);
        launchPage = p;
        launchPos = it.song != null ? pos : -1;
        launchAt = android.os.SystemClock.uptimeMillis();
        if (p.kind == SEARCH && it.recent == null) saveRecent(p);
        if (it.click != null) { it.click.run(); return; }
        if (it.queueIndex >= 0) { playFrom(p, it.queueIndex); return; }
        if (it.song != null && it.songIndex >= 0) playFrom(p, it.songIndex);
    }
    private void onLongClick(Page p, int pos) {
        if (p == null || pos < 0 || pos >= p.items.size()) return;
        Item it = p.items.get(pos);
        if (it.song != null) songMenu(p, it);
        else if (it.folder != null) folderMenu(it.folder);
        else if (it.playlist != null) playlistMenu(it.playlist, false);
        else if (it.mix != null) mixMenu(it.mix);
        else if (it.recent != null) recentMenu(p, it.recent);
    }
    /** Long-press menu: Play next, Add to queue, Add to playlist, Like, Delete (plus Remove in the queue or a playlist). */
    private void songMenu(Page p, Item it) {
        Song s = it.song;
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.SONG, s.label(), null);
        art.load(s, 160, m::setHeaderArt);
        List<Song> one = Collections.singletonList(s);
        m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(one));
        if (p == null || p.kind != QUEUE) m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(one));
        if (!s.isExternal()) {
            m.item(LibIcons.ADD_PLAYLIST, "Add to playlist", () -> actions.addToPlaylist(one));
            boolean liked = actions.stats().isLiked(s.id);
            m.item(liked ? LibIcons.HEART_FILLED : LibIcons.HEART, liked ? "Unlike" : "Like", () -> actions.toggleLike(s));
        }
        if (p != null && it.queueIndex >= 0) {
            int qi = it.queueIndex;
            m.item(LibIcons.REMOVE, "Remove from queue", () -> Player.get().removeQueueItem(qi));
        }
        if (p != null && p.kind == PLAYLIST && it.listIndex >= 0) {
            Playlist pl = playlistOf(p);
            int li = it.listIndex;
            if (pl != null) m.item(LibIcons.REMOVE, "Remove from playlist", () -> PlaylistStore.get(getContext()).removeAt(pl, li));
        }
        if (!s.isExternal()) m.item(LibIcons.DELETE, "Delete", LibSheet.DANGER, () -> actions.delete(one));
        m.show();
    }
    private void folderMenu(FolderNode f) {
        List<Song> songs = f.allSongs();
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.FOLDER, f.name, count(f.totalSongs()));
        m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(songs));
        m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(songs));
        m.item(LibIcons.ADD_PLAYLIST, "Add to playlist", () -> actions.addToPlaylist(songs));
        m.show();
    }
    private void playlistMenu(Playlist pl, boolean fromPage) {
        List<Song> songs = songsOfPlaylist(pl);
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.PLAYLIST, pl.name(), count(songs.size()));
        if (!songs.isEmpty()) art.load(songs.get(0), 160, m::setHeaderArt);
        if (!songs.isEmpty()) {
            m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(songs));
            m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(songs));
        }
        m.item(LibIcons.EDIT, "Rename", () -> actions.renamePlaylist(pl));
        m.item(LibIcons.DELETE, "Delete playlist", LibSheet.DANGER, () -> actions.deletePlaylist(pl, () -> {
            Page t = top();
            if (fromPage && t != null && t.kind == PLAYLIST) back();
        }));
        m.show();
    }

    private void mixMenu(MixBuilder.Mix mix) {
        List<Song> songs = Library.get().songs(mix.songIds);
        LibSheet m = new LibSheet(getContext());
        m.header(LibIcons.MIX, mix.name, count(songs.size()) + " · suggested");
        if (!songs.isEmpty()) art.load(songs.get(0), 160, m::setHeaderArt);
        m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(songs));
        m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(songs));
        m.item(LibIcons.ADD_PLAYLIST, "Save as playlist", () -> saveMix(mix, false));
        m.item(LibIcons.CLOSE, "Dismiss", () -> dismissMix(mix, false));
        m.show();
    }

    private void saveMix(MixBuilder.Mix mix, boolean fromPage) {
        Playlist pl = actions.saveAs(mix.name, Library.get().songs(mix.songIds));
        actions.stats().dismissMix(mix.key);
        if (fromPage) replaceTop(newPage(PLAYLIST, String.valueOf(pl.id)));
    }

    private void dismissMix(MixBuilder.Mix mix, boolean fromPage) {
        actions.stats().dismissMix(mix.key);
        actions.toast("Suggestion dismissed");
        if (fromPage) back();
    }

    private void recentMenu(Page p, String q) {
        LibSheet m = new LibSheet(getContext());
        m.title(q);
        m.item(LibIcons.CLOSE, "Remove from history", () -> { recents.remove(q); build(p); });
        m.item(LibIcons.DELETE, "Clear search history", () -> { recents.clear(); build(p); });
        m.show();
    }

    // =====================================================================================
    // Playing
    // =====================================================================================

    private Runnable onPlayStarted;
    private java.util.function.Consumer<Song> songPressed;
    private Page launchPage;
    private int launchPos = -1;
    private long launchAt;

    /** Called when a finger lands on a song row (the main screen preloads its art). */
    public void setOnSongPressed(java.util.function.Consumer<Song> c) { songPressed = c; }

    /**
     * After a song was started from a list: where its row art is, in relativeTo's coordinates, so the player's
     * cover can grow out of it. Returns false if the row is gone or was not a song row. Works once per tap.
     */
    public boolean takeLaunchRect(View relativeTo, android.graphics.RectF out) {
        Page p = launchPage;
        int pos = launchPos;
        launchPage = null;
        launchPos = -1;
        if (android.os.SystemClock.uptimeMillis() - launchAt > 1000) return false; // not from this tap
        return p != null && pos >= 0 && stack.contains(p) && p.list.getRowArtRect(pos, relativeTo, out);
    }

    /** Runs after the user starts a song from a list (the main screen opens the player). */
    public void setOnPlayStarted(Runnable r) { onPlayStarted = r; }

    private void played() { if (onPlayStarted != null) onPlayStarted.run(); }

    private void playFrom(Page p, int songIndex) {
        hideKeyboard();
        if (p.kind == QUEUE) { Player.get().playAt(songIndex); played(); return; }
        if (p.songs.isEmpty()) return;
        Player.get().play(new ArrayList<>(p.songs), Math.max(0, Math.min(songIndex, p.songs.size() - 1)), p.category);
        if (p.kind == SEARCH || p.kind == ADHOC || (p.field != null && p.field.length() > 0)) {
            adhocSource = new ArrayList<>(p.songs);
            adhocTitle = p.kind == SEARCH ? "Search: " + p.field.getText().toString().trim() : p.title;
            recordSource(ADHOC, null);
        } else {
            recordSource(p.kind, p.key);
        }
        played();
    }

    private void playList(List<Song> songs, int index, String title) {
        if (songs.isEmpty()) return;
        Player.get().play(new ArrayList<>(songs), index, Player.CATEGORY_ALBUM);
        adhocSource = new ArrayList<>(songs);
        adhocTitle = title == null ? "Now playing" : title;
        recordSource(ADHOC, null);
        played();
    }

    private void playFolder(FolderNode f) {
        List<Song> all = f.allSongs();
        if (all.isEmpty()) return;
        Player.get().play(new ArrayList<>(all), 0, Player.CATEGORY_FOLDER);
        recordSource(FOLDER, f.path);
        played();
    }

    private void recordSource(int kind, String key) {
        prefs().edit().putInt("src_kind", kind).putString("src_key", key).apply();
    }

    private SharedPreferences prefs() {
        return getContext().getApplicationContext().getSharedPreferences("library_ui", Context.MODE_PRIVATE);
    }

    // =====================================================================================
    // Building pages
    // =====================================================================================

    private void build(Page p) {
        p.items.clear();
        p.songs.clear();
        p.list.clearEmpty();
        p.list.setFastScrollMode(LibraryListView.FAST_AUTO);
        p.list.setDragListener(null);
        p.list.setSwipeListener(null);
        switch (p.kind) {
            case HOME: buildHome(p); break;
            case ALL_SONGS: buildAllSongs(p); break;
            case RECENT: buildRecent(p); break;
            case LIKED: buildLiked(p); break;
            case MOST: buildMost(p); break;
            case RECENT_PLAYED: buildRecentPlayed(p); break;
            case FOLDER: buildFolder(p); break;
            case SHARED: buildShared(p); break;
            case PLAYLISTS: buildPlaylists(p); break;
            case PLAYLIST: buildPlaylist(p); break;
            case MIX: buildMix(p); break;
            case QUEUE: buildQueue(p); break;
            case SEARCH: buildSearch(p); break;
            case SETTINGS: buildSettings(p); break;
            case ADHOC: buildAdhoc(p); break;
            default: break;
        }
        if (p.field != null) {
            p.heading.setText(p.title);
            if (p.kind != SEARCH && p.field.length() > 0) {
                String query = dev.player.library.Text.fold(p.field.getText().toString().trim());
                p.items.removeIf(it -> it.song == null || !dev.player.library.Text.fold(it.song.label()).contains(query));
                p.songs.clear();
                for (Item it : p.items) {
                    it.songIndex = p.songs.size();
                    p.songs.add(it.song);
                }
                if (p.items.isEmpty()) p.list.setEmpty(Icons.SEARCH, "No matches", null, null, null);
            }
            if (p.kind != SEARCH) p.songCount.setText(count(p.songs.size()));
            p.shuffle.setEnabled(!p.songs.isEmpty());
            p.shuffle.setAlpha(p.songs.isEmpty() ? .4f : 1f);
        }
        List<Row> rows = new ArrayList<>(p.items.size());
        for (Item it : p.items) rows.add(it.row);
        p.list.setRows(rows);
        applyNowPlaying(p, Player.get().getCurrent());
        if (stack.contains(p)) configureBar(p);
    }

    private void applyNowPlaying(Page p, Song s) {
        if (p.kind == QUEUE) {
            Player pl = Player.get();
            p.list.setNowPlaying(pl.getIndex() >= 0 ? Integer.valueOf(pl.getIndex()) : null);
        } else {
            p.list.setNowPlaying(s == null ? null : Long.valueOf(s.id));
        }
    }

    // ---------------- home ----------------

    Runnable settings, appMenu, rescan;
    boolean searching() { return top() != null && top().kind == SEARCH; }

    private void buildHome(Page p) {
        p.title = "Library";
        if (p.home == null) {
            p.list.setTopBarVisible(false, Ui.dpi(10));
            p.home = new LibHomeHeader(getContext());
            p.home.setActions(settings, appMenu, rescan);
            p.list.setHeaderView(p.home);
        }
        LibHomeHeader h = p.home;
        Library lib = Library.get();
        Context c = getContext();
        h.clearTiles();
        h.showRescan(Library.hasPermission(c) && MusicFolders.isChosen(c));
        if (!Library.hasPermission(c)) {
            h.setMessage(Icons.LIBRARY, "Allow access to your music",
                    "Muse needs permission to find the songs on this phone.", "Allow access", actions::askPermission);
            return;
        }
        if (!MusicFolders.isChosen(c)) {
            h.setMessage(Icons.FOLDER, "Choose your music folder",
                    "Pick the folder that holds your songs. Only songs inside it show up here.", "Choose folder",
                    actions::pickMusicFolder);
            return;
        }
        if (!lib.isLoaded()) {
            h.setMessage(-1, "Finding your music…", null, null, null);
            return;
        }
        if (lib.songs().isEmpty()) {
            String msg = lib.hiddenCount() > 0
                    ? lib.hiddenCount() + " songs are hidden: too short, in a left-out folder, or voice and call recordings."
                    : "Your music folders have no songs yet. Add another folder, or copy songs into them.";
            h.setMessage(Icons.SONG, "No music found", msg, "Music folders", () -> push(newPage(SETTINGS, null)));
            return;
        }
        h.setMessage(0, null, null, null, null);

        List<Song> recent = recentSongs();
        Stats st = actions.stats();
        h.addTile(LibIcons.RECENT_ADDED, "Recently added", String.valueOf(recent.size()), () -> push(newPage(RECENT, null)));
        int received = 0;
        for (Folder f : PlaylistStore.get(c).sharedFolders()) received += f.songs.size();
        h.addTile(Icons.PEOPLE, "Shared songs", received == 0 ? "" : String.valueOf(received),
                () -> push(newPage(SHARED, null)));
        h.addTile(Icons.SONG, "All songs", String.valueOf(lib.songs().size()), () -> push(newPage(ALL_SONGS, null)));
        int lists = PlaylistStore.get(c).all().size();
        h.addTile(Icons.PLAYLIST, "Playlists", lists == 0 ? "" : String.valueOf(lists), () -> push(newPage(PLAYLISTS, null)));
        int liked = lib.songs(st.liked()).size();
        h.addTile(LibIcons.HEART, "Liked songs", liked == 0 ? "" : String.valueOf(liked), () -> push(newPage(LIKED, null)));
        FolderNode root = lib.folderRoot();
        int folders = lib.folders().size();
        if (root != null) h.addTile(Icons.FOLDER, "Folders", String.valueOf(folders),
                () -> push(newPage(FOLDER, null)));

        h.addTile(LibIcons.HISTORY, "Recently played", "", () -> push(newPage(RECENT_PLAYED, null)));
        h.addTile(Icons.QUEUE, "Queue", "", () -> push(newPage(QUEUE, null)));
    }

    /** Songs added in the last 60 days (at least the newest 50, at most 500), newest first. */
    private List<Song> recentSongs() {
        List<Song> all = Sort.sorted(Library.get().songs(), Sort.DATE_ADDED, false);
        long cut = System.currentTimeMillis() / 1000 - 60L * 24 * 3600;
        int n = 0;
        while (n < all.size() && n < 500 && (n < 50 || all.get(n).dateAdded >= cut)) n++;
        return new ArrayList<>(all.subList(0, n));
    }

    // ---------------- song lists ----------------

    private LibPageHeader header(Page p, String title, String info) {
        p.title = title;
        if (p.header == null) {
            p.header = new LibPageHeader(getContext());
            if (p.field == null) p.list.setHeaderView(p.header);
        }
        p.header.set(title, info);
        p.header.clearButtons();
        p.list.getTopBar().setTitle(title);
        return p.header;
    }

    private void playButton(Page p) {
        if (p.field == null && !p.songs.isEmpty()) p.header.addButton(Icons.PLAY, "Play", true, () -> playFrom(p, 0));
    }

    private static Row songRow(Song s, String meta) {
        return new Row(s.title, s.artist.replace("; ", ", "),
                meta != null ? meta : formatTime(s.duration), Row.TRACK, s);
    }

    private Item songItem(Page p, Song s, String meta) {
        Row r = songRow(s, meta);
        r.id = s.id;
        Item it = new Item();
        it.row = r;
        it.song = s;
        it.songIndex = p.songs.size();
        p.songs.add(s);
        p.items.add(it);
        return it;
    }

    private void headerRow(Page p, String title) {
        Item it = new Item();
        it.row = Row.header(title);
        p.items.add(it);
    }
    private void buildAllSongs(Page p) {
        List<Song> all = Library.get().songs(); // kept in title order by the library
        header(p, "All songs", count(all.size()) + " \u00B7 " + totalTime(all));
        for (Song s : all) songItem(p, s, null);
        playButton(p);
        if (all.isEmpty()) p.list.setEmpty(Icons.SONG, "No songs", "Songs in your music folders show up here.", null, null);
    }

    private void buildShared(Page p) {
        PlaylistStore store = PlaylistStore.get(getContext());
        List<Folder> folders = store.sharedFolders();
        if (p.key == null) {
            for (Folder f : folders) {
                Item item = new Item();
                item.row = new Row(f.label, null, count(f.songs.size()), Row.ALBUM, null);
                item.row.icon = Icons.FOLDER;
                item.row.style = Row.SMALL;
                item.playlist = store.get(f.playlistId);
                item.click = () -> push(newPage(SHARED, f.path));
                p.items.add(item);
                p.songs.addAll(f.songs);
            }
            header(p, "Shared songs", folders.isEmpty() ? null : count(p.songs.size()));
            if (folders.isEmpty()) {
                p.list.setEmpty(Icons.PEOPLE, "No shared songs yet", "Listen together to save a group playlist here.",
                        "Open Huddle", () -> getContext().startActivity(new Intent(getContext(), dev.player.huddle.HuddleActivity.class)));
            } else {
                p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
            }
            return;
        }
        for (Folder f : folders) {
            if (!f.path.equals(p.key)) continue;
            header(p, f.label, count(f.songs.size()) + " · " + totalTime(f.songs));
            Playlist master = store.get(f.playlistId);
            if (master != null) {
                p.header.addButton(LibIcons.EDIT, "Rename", false, () -> actions.renamePlaylist(master));
                List<Playlist> sessions = store.sessions(master.id);
                for (Playlist session : sessions) playlistItem(p, session, PLAYLIST);
                if (!sessions.isEmpty() && !f.songs.isEmpty()) headerRow(p, "All songs");
            }
            for (Song song : f.songs) songItem(p, song, null);
            p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
            playButton(p);
            return;
        }
        header(p, "Shared songs", null);
        p.list.setEmpty(Icons.FOLDER, "Folder unavailable", "No saved songs are visible.", null, null);
    }

    private void buildRecent(Page p) {
        List<Song> list = recentSongs();
        header(p, "Recently added", count(list.size()));
        for (Song song : list) songItem(p, song, null);
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        playButton(p);
        if (list.isEmpty()) p.list.setEmpty(LibIcons.RECENT_ADDED, "Nothing new", "Songs you add to the phone show up here.", null, null);
    }

    private void buildLiked(Page p) {
        List<Song> list = Library.get().songs(actions.stats().liked());
        header(p, "Liked songs", list.isEmpty() ? null : count(list.size()) + " · " + totalTime(list));
        for (Song s : list) songItem(p, s, null);
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        playButton(p);
        if (list.isEmpty()) p.list.setEmpty(LibIcons.HEART, "No liked songs yet", "Long-press a song and tap Like.", null, null);
    }

    private void buildMost(Page p) {
        Stats st = actions.stats();
        List<Song> list = Library.get().songs(st.mostPlayed(100));
        header(p, "Most played", list.isEmpty() ? null : "Your top " + list.size());
        for (Song s : list) {
            int n = st.count(s.id);
            songItem(p, s, n + (n == 1 ? " play" : " plays"));
        }
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        playButton(p);
        if (list.isEmpty()) p.list.setEmpty(LibIcons.MOST_PLAYED, "Nothing played yet", "Songs you play often show up here.", null, null);
    }

    private void buildRecentPlayed(Page p) {
        Stats st = actions.stats();
        List<Song> list = Library.get().songs(st.recentlyPlayed(100));
        header(p, "Recently played", null);
        long now = System.currentTimeMillis();
        for (Song s : list) {
            long t = st.lastPlayed(s.id);
            songItem(p, s, DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS).toString());
        }
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        playButton(p);
        if (list.isEmpty()) p.list.setEmpty(LibIcons.HISTORY, "Nothing played yet", "Songs you play show up here.", null, null);
    }

    private void buildAdhoc(Page p) {
        List<Song> list = p.fixed == null ? Collections.emptyList() : p.fixed;
        // drop songs that were deleted since
        ArrayList<Song> live = new ArrayList<>();
        for (Song s : list) if (s.isExternal() || Library.get().song(s.id) != null) live.add(s);
        header(p, p.title, count(live.size()) + " · " + totalTime(live));
        for (Song s : live) songItem(p, s, null);
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        if (live.isEmpty()) p.list.setEmpty(Icons.SONG, "No songs", null, null, null);
    }

    // ---------------- folders ----------------

    private void buildFolder(Page p) {
        Library lib = Library.get();
        FolderNode root = lib.folderRoot();
        FolderNode n = p.key == null ? root : lib.folderNode(p.key);
        p.category = Player.CATEGORY_FOLDER;
        if (n == null) {
            header(p, p.key == null ? "Folders" : p.key.substring(p.key.lastIndexOf('/') + 1), null);
            p.list.setEmpty(Icons.FOLDER, "This folder is gone", "It was removed or hidden.", null, null);
            return;
        }
        boolean isRoot = n == root;
        int subs = n.children.size();
        String info = (subs > 0 ? subs + (subs == 1 ? " folder" : " folders") + " · " : "") + count(n.totalSongs());
        LibPageHeader h = header(p, isRoot ? "Folders" : n.name, info);
        for (FolderNode f : n.children) {
            Row r = new Row(f.name, f.children.isEmpty() ? null : f.children.size() + (f.children.size() == 1 ? " folder" : " folders"),
                    String.valueOf(f.totalSongs()), Row.ALBUM, null);
            r.style = Row.SMALL;
            r.icon = Icons.FOLDER;
            Item it = new Item();
            it.row = r;
            it.folder = f;
            it.click = () -> push(newPage(FOLDER, f.path));
            p.items.add(it);
        }
        if (!n.songs.isEmpty()) {
            if (subs > 0) headerRow(p, "Songs");
            for (Song s : n.songs) songItem(p, s, null);
        }
        if (subs > 0 && !n.songs.isEmpty()) p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        if (n.totalSongs() > 0) h.addButton(Icons.PLAY, "Play", true, () -> playFolder(n));
    }

    // ---------------- playlists ----------------

    private void buildPlaylists(Page p) {
        header(p, "Playlists", null);
        Context c = getContext();
        Library lib = Library.get();
        List<Playlist> mine = PlaylistStore.get(c).all();
        for (Playlist pl : mine) playlistItem(p, pl, PLAYLIST);

        // suggested mixes from listening habits
        HashSet<Long> valid = new HashSet<>();
        for (Song s : lib.songs()) valid.add(s.id);
        List<MixBuilder.Mix> mixes = lib.isLoaded() ? actions.stats().suggestedMixes(valid, new MixBuilder.Info() {
            @Override public String title(long id) { Song s = lib.song(id); return s == null ? null : s.title; }
            @Override public String artist(long id) { Song s = lib.song(id); return s == null ? null : s.artist; }
        }) : Collections.emptyList();
        if (!mixes.isEmpty()) {
            headerRow(p, "Suggested");
            for (MixBuilder.Mix mix : mixes) {
                List<Song> songs = lib.songs(mix.songIds);
                Row r = new Row(mix.name, "Songs you often play together", count(songs.size()) + " · " + totalTime(songs),
                        Row.ALBUM, songs.isEmpty() ? null : songs.get(0));
                r.icon = LibIcons.MIX;
                Item it = new Item();
                it.row = r;
                it.mix = mix;
                it.click = () -> push(newPage(MIX, mix.key));
                p.items.add(it);
            }
        }

        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        p.header.setInfo(mine.isEmpty() ? null : PlaylistStore.count(mine.size()));
        p.header.addButton(LibIcons.PLUS, "New playlist", true, () -> actions.newPlaylist(null, this::openPlaylist));
        if (mine.isEmpty() && mixes.isEmpty()) {
            p.list.setEmpty(Icons.PLAYLIST, "No playlists yet",
                    "Make one here, or long-press any song and tap Add to playlist. Mixes of songs you often play together show up here too.",
                    null, null);
        }
    }

    private void playlistItem(Page p, Playlist pl, int kind) {
        List<Song> songs = songsOfPlaylist(pl);
        Row r = new Row(pl.name(), count(songs.size()), songs.isEmpty() ? null : totalTime(songs), Row.ALBUM,
                songs.isEmpty() ? null : songs.get(0));
        r.icon = Icons.PLAYLIST;
        Item it = new Item();
        it.row = r;
        it.playlist = pl;
        it.click = () -> push(newPage(kind, String.valueOf(pl.id)));
        p.items.add(it);
    }
    private Playlist playlistOf(Page p) {
        if (p.key == null || p.kind != PLAYLIST) return null;
        try { return PlaylistStore.get(getContext()).get(Long.parseLong(p.key)); } catch (NumberFormatException e) { return null; }
    }

    private List<Song> songsOfPlaylist(Playlist pl) { return Library.get().songs(pl.songIds()); }

    private void buildPlaylist(Page p) {
        Playlist pl = playlistOf(p);
        if (pl == null) {
            header(p, "Playlist", null);
            p.list.setEmpty(Icons.PLAYLIST, "This playlist is gone", null, null, null);
            return;
        }
        Library lib = Library.get();
        List<Long> ids = pl.songIds();
        int shown = 0;
        for (int i = 0; i < ids.size(); i++) {
            Song s = lib.song(ids.get(i));
            if (s == null) continue;
            Item it = songItem(p, s, null);
            it.listIndex = i;
            it.row.handle = true;
            shown++;
        }
        header(p, pl.name(), shown == 0 ? null : count(shown) + " · " + totalTime(p.songs));
        playButton(p);
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        p.list.setDragListener((from, to) -> {
            if (from < 0 || to < 0 || from >= p.items.size() || to >= p.items.size()) return;
            PlaylistStore.get(getContext()).move(pl, p.items.get(from).listIndex, p.items.get(to).listIndex);
        });
        if (shown == 0) p.list.setEmpty(Icons.PLAYLIST, "No songs yet",
                "Long-press any song and tap Add to playlist.", null, null);
    }

    private void buildMix(Page p) {
        MixBuilder.Mix mix = null;
        Library lib = Library.get();
        HashSet<Long> valid = new HashSet<>();
        for (Song s : lib.songs()) valid.add(s.id);
        for (MixBuilder.Mix m : actions.stats().suggestedMixes(valid, new MixBuilder.Info() {
            @Override public String title(long id) { Song s = lib.song(id); return s == null ? null : s.title; }
            @Override public String artist(long id) { Song s = lib.song(id); return s == null ? null : s.artist; }
        })) if (m.key.equals(p.key)) mix = m;
        if (mix == null) {
            header(p, "Mix", null);
            p.list.setEmpty(LibIcons.MIX, "This mix is gone", "It was saved or dismissed.", null, null);
            return;
        }
        List<Song> songs = lib.songs(mix.songIds);
        LibPageHeader h = header(p, mix.name, count(songs.size()) + " · " + totalTime(songs) + " · songs you often play together");
        for (Song s : songs) songItem(p, s, null);
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        playButton(p);
        MixBuilder.Mix m = mix;
        h.addButton(LibIcons.ADD_PLAYLIST, "Save", false, () -> saveMix(m, true));
        h.addButton(LibIcons.CLOSE, "Dismiss", false, () -> dismissMix(m, true));
    }

    // ---------------- queue ----------------

    private void buildQueue(Page p) {
        Player pl = Player.get();
        List<Song> q = pl.getQueue();
        LibPageHeader h = header(p, "Queue", q.isEmpty() ? null : count(q.size()) + " · " + totalTime(q));
        for (int i = 0; i < q.size(); i++) {
            Song s = q.get(i);
            Row r = songRow(s, null);
            r.id = i;
            r.handle = true;
            Item it = new Item();
            it.row = r;
            it.song = s;
            it.queueIndex = i;
            p.items.add(it);
            p.songs.add(s);
        }
        if (q.size() > 0) {
            h.addButton(LibIcons.ADD_PLAYLIST, "Save as playlist", false, () -> actions.newPlaylist(pl.getQueue(), null));
            if (q.size() > 1) h.addButton(LibIcons.CLOSE, "Clear", false, () -> LibSheet.confirm(getContext(),
                    "Clear the queue?", "Every song except the one playing is removed.", "Clear", false, actions::clearQueue));
        }
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        p.list.setDragListener((from, to) -> Player.get().moveQueueItem(from, to));
        p.list.setSwipeListener(new LibraryListView.SwipeListener() {
            @Override public boolean canSwipe(int pos) { return pos >= 0 && pos < p.items.size() && p.items.get(pos).queueIndex >= 0; }
            @Override public void onSwiped(int pos) {
                if (pos < p.items.size()) Player.get().removeQueueItem(p.items.get(pos).queueIndex);
            }
        });
        if (q.isEmpty()) p.list.setEmpty(Icons.QUEUE, "The queue is empty", "Play a song, or long-press one and tap Add to queue.", null, null);
    }

    private void scrollQueueToCurrent(Page p) {
        int i = Player.get().getIndex();
        if (i >= 0 && i < p.items.size()) p.list.scrollToRowCentered(i);
    }

    // ---------------- search ----------------

    private void makeSearchView(Page p) {
        Context c = getContext();
        FrameLayout root = new FrameLayout(c);
        root.addView(p.list, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        p.list.setTopBarVisible(false, Ui.dpi(132));
        p.list.setHeaderView(new View(c));
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(Ui.dpi(18), topInset + Ui.dpi(8), Ui.dpi(18), Ui.dpi(10));
        bar.setBackgroundColor(Palette.get(c).background);
        LinearLayout actions = new LinearLayout(c);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        ImageView backB = iconButton(c, Icons.BACK, "Back");
        backB.setImageResource(R.drawable.muse_back);
        backB.setBackground(Ui.ripple(Ui.NAV_CARD, 24));
        backB.setOnClickListener(v -> back());
        actions.addView(backB, new LinearLayout.LayoutParams(Ui.dpi(46), Ui.dpi(46)));

        LinearLayout labels = new LinearLayout(c);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(Ui.dpi(14), 0, Ui.dpi(8), 0);
        p.heading = new TextView(c);
        p.heading.setTextSize(24);
        p.heading.setLetterSpacing(-.025f);
        p.heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        p.heading.setTextColor(Ui.TEXT_PRIMARY);
        p.heading.setSingleLine();
        p.heading.setIncludeFontPadding(false);
        p.heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(p.heading);
        if (p.kind != SEARCH) {
            p.songCount = new TextView(c);
            p.songCount.setTextColor(Ui.TEXT_SECONDARY);
            p.songCount.setTextSize(13);
            p.songCount.setIncludeFontPadding(false);
            labels.addView(p.songCount);
        }
        actions.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        p.shuffle = iconButton(c, Icons.SHUFFLE, "Shuffle songs");
        p.shuffle.setImageResource(R.drawable.muse_shuffle);
        p.shuffle.setColorFilter(0xFF000000);
        p.shuffle.setBackground(Ui.ripple(Ui.TEXT_PRIMARY, 24));
        p.shuffle.setOnClickListener(v -> {
            if (p.songs.isEmpty()) return;
            playFrom(p, new java.util.Random().nextInt(p.songs.size()));
            Player.get().setShuffle(true);
        });
        actions.addView(p.shuffle, new LinearLayout.LayoutParams(Ui.dpi(46), Ui.dpi(46)));
        actions.setMinimumHeight(Ui.dpi(56));
        bar.addView(actions);
        LinearLayout searchRow = new LinearLayout(c);
        FrameLayout pill = new FrameLayout(c);
        GradientDrawable bg = Ui.rounded(Ui.NAV_CARD, 16);
        bg.setStroke(Ui.dpi(1), 0xFF242424);
        pill.setBackground(bg);
        EditText f = new EditText(c);
        f.setHint("Find a song or artist");
        f.setCompoundDrawablesWithIntrinsicBounds(R.drawable.muse_search, 0, 0, 0);
        f.setCompoundDrawablePadding(Ui.dpi(10));
        f.setSingleLine(true);
        f.setBackground(null);
        f.setTextColor(Ui.TEXT_PRIMARY);
        f.setHintTextColor(Ui.TEXT_META);
        f.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        f.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        f.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_FILTER);
        f.setPadding(Ui.dpi(18), 0, Ui.dpi(44), 0);
        pill.addView(f, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(48)));
        ImageView clear = iconButton(c, LibIcons.CLOSE, "Clear");
        clear.setImageResource(R.drawable.muse_close);
        clear.setVisibility(GONE);
        clear.setOnClickListener(v -> { f.setText(""); focusSearch(p, 0); });
        pill.addView(clear, new FrameLayout.LayoutParams(Ui.dpi(44), Ui.dpi(44), Gravity.END | Gravity.CENTER_VERTICAL));
        searchRow.addView(pill, new LinearLayout.LayoutParams(0, Ui.dpi(48), 1));
        if (p.kind == RECENT_PLAYED) {
            TextView most = LibEmptyView.pill(c, "Most played", false);
            most.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
            most.setTextSize(14);
            most.setOnClickListener(v -> push(newPage(MOST, null)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dpi(48));
            lp.leftMargin = Ui.dpi(8);
            searchRow.addView(most, lp);
            f.setHint("Search");
        }
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.topMargin = Ui.dpi(10);
        bar.addView(searchRow, searchLp);
        bar.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (b - t != ob - ot) p.list.setTopBarVisible(false, b - t - topInset);
        });
        root.addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP));
        p.field = f;
        p.view = root;
        Runnable run = () -> { if (stack.contains(p) || top() == null) build(p); };
        f.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) {
                clear.setVisibility(e.length() > 0 ? VISIBLE : GONE);
                main.removeCallbacks(run);
                main.postDelayed(run, 90);
            }
        });
        f.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH) { if (p.kind == SEARCH) saveRecent(p); hideKeyboard(); return true; }
            return false;
        });
        p.list.setOnScrollStart(this::hideKeyboard);
    }

    private void buildSearch(Page p) {
        p.title = "Search";
        String q = p.field == null ? "" : p.field.getText().toString().trim();
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        if (q.isEmpty()) {
            List<String> recent = recents.list();
            if (!recent.isEmpty()) headerRow(p, "Recent searches");
            for (String r : recent) {
                Row row = new Row(r, null, null, Row.ALBUM, null);
                row.style = Row.SMALL;
                row.icon = LibIcons.HISTORY;
                Item it = new Item();
                it.row = row;
                it.recent = r;
                it.click = () -> { p.field.setText(r); p.field.setSelection(r.length()); };
                p.items.add(it);
            }
            List<Song> all = Library.get().songs();
            if (!all.isEmpty()) {
                headerRow(p, "On this phone  ·  " + count(all.size()));
                for (Song song : all) songItem(p, song, null);
            } else if (recent.isEmpty()) p.list.setEmpty(Icons.SEARCH, "Search your music", "Find songs, folders and playlists.", null, null);
            return;
        }
        Search.Results r = Search.run(q, Library.get(), PlaylistStore.get(getContext()).all(), 100, 20);
        if (!r.songs.isEmpty()) {
            headerRow(p, r.songTotal > r.songs.size() ? "Songs (top " + r.songs.size() + " of " + r.songTotal + ")" : "Songs");
            for (Song s : r.songs) songItem(p, s, null);
        }
        if (!r.folders.isEmpty()) {
            headerRow(p, "Folders");
            for (FolderNode f : r.folders) {
                Row row = new Row(f.name, f.parent == null ? null : shortPath(f.parent.path), String.valueOf(f.totalSongs()), Row.ALBUM, null);
                row.style = Row.SMALL;
                row.icon = Icons.FOLDER;
                Item it = new Item();
                it.row = row;
                it.folder = f;
                it.click = () -> push(newPage(FOLDER, f.path));
                p.items.add(it);
            }
        }
        if (!r.playlists.isEmpty()) {
            headerRow(p, "Playlists");
            for (Playlist pl : r.playlists) playlistItem(p, pl, PLAYLIST);
        }
        if (r.isEmpty()) p.list.setEmpty(Icons.SEARCH, "No results", "Nothing matches “" + q + "”.", null, null);
    }

    private void saveRecent(Page p) {
        if (p.field != null) recents.add(p.field.getText().toString());
    }

    private void focusSearch(Page p, long delay) {
        if (p.field == null) return;
        p.field.postDelayed(() -> {
            if (top() != p || !isShown()) return;
            p.field.requestFocus();
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(p.field, InputMethodManager.SHOW_IMPLICIT);
        }, delay);
    }

    void hideKeyboard() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null && getWindowToken() != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        Page t = top();
        if (t != null && t.field != null) t.field.clearFocus();
    }

    // ---------------- settings ----------------
    /** Music folders: the folders the library reads, add and remove. */
    private void buildSettings(Page p) {
        Context c = getContext();
        header(p, "Music folders", "Only songs inside these folders are in the library.");
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        for (String path : MusicFolders.get(c)) {
            Row r = new Row(MusicFolders.label(path), shortPath(path), null, Row.ALBUM, null);
            r.style = Row.SMALL;
            r.icon = Icons.FOLDER;
            Item it = new Item();
            it.row = r;
            it.click = () -> actions.removeMusicFolder(path);
            p.items.add(it);
        }
        p.header.addButton(LibIcons.PLUS, "Add folder", true, actions::pickMusicFolder);
        if (!p.items.isEmpty()) p.header.addButton(Icons.REFRESH, "Rescan", false, rescan);
        if (p.items.isEmpty()) p.list.setEmpty(Icons.FOLDER, "No music folder yet", "Add the folder that holds your songs.", null, null);
    }

    // =====================================================================================
    // Sorting
    // =====================================================================================

    // =====================================================================================
    // Helpers
    // =====================================================================================

    private List<Song> songsOf(Item it) {
        if (it.song != null) return Collections.singletonList(it.song);
        if (it.folder != null) return it.folder.allSongs();
        if (it.playlist != null) return songsOfPlaylist(it.playlist);
        if (it.mix != null) return Library.get().songs(it.mix.songIds);
        return Collections.emptyList();
    }

    private static ImageView iconButton(Context c, int icon, String desc) {
        ImageView b = new ImageView(c);
        b.setImageDrawable(LibIcons.make(c, icon, Ui.TEXT_PRIMARY, 24));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(desc);
        b.setBackground(Ui.ripple(0, 24));
        Ui.pressScale(b, .92f);
        return b;
    }

    private static int indexOf(List<Song> songs, Song s) {
        if (s == null) return -1;
        for (int i = 0; i < songs.size(); i++) if (songs.get(i).id == s.id) return i;
        return -1;
    }

    private static String count(int n) { return n + (n == 1 ? " song" : " songs"); }

    private static String shortPath(String path) {
        String root = MusicFolders.primaryRoot();
        return MusicFolders.inside(path, root) ? "Phone" + path.substring(root.length()) : path;
    }

    /** "1h 20m" or "45 min" for a list of songs. */
    static String totalTime(List<Song> songs) {
        long ms = 0;
        for (Song s : songs) ms += Math.max(0, s.duration);
        long min = Math.round(ms / 60000.0);
        if (min < 60) return Math.max(min, ms > 0 ? 1 : 0) + " min";
        return (min / 60) + "h " + (min % 60) + "m";
    }

    /** m:ss or h:mm:ss. */
    public static String formatTime(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }
}
