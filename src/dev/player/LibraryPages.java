package dev.player;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.player.library.ArtLoader;
import dev.player.library.FolderNode;
import dev.player.library.Library;
import dev.player.library.MixBuilder;
import dev.player.library.MusicFolders;
import dev.player.library.Song;
import dev.player.library.Sort;
import dev.player.library.Stats;
import dev.player.playback.Player;
import dev.player.playlists.PhonePlaylists;
import dev.player.playlists.Playlist;
import dev.player.playlists.PlaylistStore;
import dev.player.search.RecentSearches;
import dev.player.search.Search;
import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.LibHomeHeader;
import dev.player.ui.LibIcons;
import dev.player.ui.LibPageHeader;
import dev.player.ui.LibSheet;
import dev.player.ui.LibTopBar;
import dev.player.ui.LibraryListView;
import dev.player.ui.LibraryListView.Row;
import dev.player.ui.PageTransitions;
import dev.player.ui.Ui;

/**
 * The library: a stack of pages with zoom transitions between them. Home, All songs, Recently added, Liked songs,
 * Folders, Most played, Recently played, Playlists (with suggested mixes and the phone's own playlists), Queue,
 * Search and Library settings. Every row has a long-press menu; lists support multi-select.
 */
public class LibraryPages extends FrameLayout implements Player.Listener {

    // page kinds
    private static final int HOME = 0, ALL_SONGS = 1, RECENT = 2, LIKED = 3, MOST = 4, RECENT_PLAYED = 5, FOLDER = 6,
            PLAYLISTS = 7, PLAYLIST = 8, PHONE_PLAYLIST = 9, MIX = 10, QUEUE = 11, SEARCH = 12, SETTINGS = 13, ADHOC = 14;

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
        String title = "";
        final ArrayList<Item> items = new ArrayList<>();
        final ArrayList<Song> songs = new ArrayList<>();
        /** ADHOC pages: their fixed songs. */
        List<Song> fixed;
        int category = Player.CATEGORY_ALBUM;
        boolean selecting;

        Page(int kind, String key) {
            this.kind = kind;
            this.key = key;
            list = makeList();
            view = list;
        }
    }

    private final ArrayList<Page> stack = new ArrayList<>();
    private final FrameLayout host;
    private final LinearLayout selBar;
    private final ArtLoader art;
    private final LibraryActions actions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RecentSearches recents;
    private int topInset, bottomInset, bottomReserve = Ui.dpi(108);
    private boolean animating;
    private int libVersion = -1;

    private static List<Playlist> phoneLists = Collections.emptyList();
    private static int phoneListsVersion = -1;
    private static boolean phoneListsLoading;
    /** Songs of the last ADHOC source (search results, a list given by showSourceFor). */
    private static List<Song> adhocSource;
    private static String adhocTitle;

    private final Runnable onLibrary = this::refresh;
    private final Runnable onPlaylists = () -> rebuild(PLAYLISTS, PLAYLIST, HOME, SEARCH);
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
        selBar = buildSelectionBar(c);
        addView(selBar, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(64), Gravity.BOTTOM));
    }

    LibraryActions actions() { return actions; }

    // =====================================================================================
    // Public API (MainScreen / MainActivity)
    // =====================================================================================

    /** Sets the status bar and nav bar space and the space kept clear for the nav card. */
    public void setInsets(int top, int bottom, int reserve) {
        topInset = top; bottomInset = bottom; bottomReserve = reserve;
        for (Page p : stack) applyInsets(p);
        LayoutParams lp = (LayoutParams) selBar.getLayoutParams();
        lp.bottomMargin = bottom + reserve + Ui.dpi(4);
        lp.leftMargin = lp.rightMargin = Ui.dpi(12);
        selBar.setLayoutParams(lp);
    }

    /** Shows the home page with no animation. */
    public void showHome() {
        hideKeyboard();
        exitSelect();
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
        if (kind == FOLDER && !cur.isExternal() && Library.get().folderOf(cur) != null) { showFolderOf(cur); return; }
        if (kind == ADHOC && adhocSource != null && indexOf(adhocSource, cur) >= 0) {
            showSourceFor(adhocSource, adhocTitle);
            return;
        }
        if (kind >= 0 && kind != ADHOC && kind != FOLDER && kind != QUEUE) {
            showHome();
            Page p = newPage(kind, key);
            if (indexOf(p.songs, cur) >= 0) {
                if (kind == PLAYLIST || kind == PHONE_PLAYLIST || kind == MIX) showOnTop(newPage(PLAYLISTS, null), null);
                showOnTop(p, cur);
                return;
            }
        }
        showQueue();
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

    /** Goes back one page (or leaves select mode); returns false when already on the home page. */
    public boolean back() {
        Page top = top();
        if (top != null && top.selecting) { exitSelect(); return true; }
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

    private Page newPage(int kind, String key) {
        Page p = new Page(kind, key);
        if (kind == SEARCH) makeSearchView(p);
        build(p);
        return p;
    }

    private LibraryListView makeList() {
        LibraryListView v = new LibraryListView(getContext());
        v.setArtLoader((key, size, cb) -> {
            if (key instanceof Song) art.load((Song) key, size, cb::accept);
            else cb.accept(null);
        });
        v.setInsets(topInset, bottomInset);
        v.setBottomReserve(bottomReserve);
        v.setListener(new LibraryListView.Listener() {
            @Override public void onRowClick(int pos, Row row) { onClick(pageOf(v), pos); }
            @Override public void onRowLongClick(int pos, Row row) { onLongClick(pageOf(v), pos); }
        });
        return v;
    }

    private void applyInsets(Page p) {
        p.list.setInsets(topInset, bottomInset);
        p.list.setBottomReserve(bottomReserve + (p.selecting ? Ui.dpi(72) : 0));
        if (p.kind == SEARCH && p.view instanceof ViewGroup) {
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
        exitSelect();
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
        if (p.selecting) {
            bar.setBack(LibIcons.CLOSE, this::exitSelect);
            bar.setTitle(selectedCount(p) + " selected");
            bar.setTitleAlwaysVisible(true);
            bar.addAction(LibIcons.SELECT, "Select all", () -> selectAll(p));
            return;
        }
        bar.setTitleAlwaysVisible(false);
        bar.setTitle(p.title);
        boolean root = !stack.isEmpty() && stack.get(0) == p;
        bar.setBack(Icons.BACK, root ? null : this::back);
        switch (p.kind) {
            case HOME:
                if (MusicFolders.isChosen(getContext()))
                    bar.addAction(LibIcons.SETTINGS, "Library settings", () -> push(newPage(SETTINGS, null)));
                break;
            case ALL_SONGS:
                bar.addAction(LibIcons.SORT, "Sort", () -> sortMenu(p, "songs", Sort.BY_TITLE));
                break;
            case FOLDER:
                bar.addAction(LibIcons.SORT, "Sort", () -> sortMenu(p, "folder", Sort.BY_FILE_NAME));
                break;
            case PLAYLISTS:
                bar.addAction(LibIcons.IMPORT, "Import M3U file", actions::importM3u);
                break;
            case PLAYLIST: {
                Playlist pl = playlistOf(p);
                if (pl != null) bar.addAction(Icons.MORE, "More", () -> playlistMenu(pl, true));
                break;
            }
            default:
                break;
        }
    }

    private boolean canSelect(Page p) { return p.kind != HOME && p.kind != SETTINGS; }

    private void enterSelect(Page p, int pos) {
        if (p == null || !canSelect(p)) return;
        for (Item it : p.items) it.row.checked = false;
        p.selecting = true;
        if (pos >= 0 && pos < p.items.size() && p.items.get(pos).selectable()) p.items.get(pos).row.checked = true;
        p.list.setSelecting(true);
        p.list.refreshRows();
        applyInsets(p);
        configureBar(p);
        selBar.setVisibility(VISIBLE);
        selBar.setAlpha(0f);
        selBar.setTranslationY(Ui.dp(24));
        selBar.animate().alpha(1f).translationY(0).setDuration(250).setInterpolator(Ease.DECEL2).start();
        updateSelBar(p);
    }

    private void exitSelect() {
        Page p = top();
        if (p == null || !p.selecting) return;
        p.selecting = false;
        for (Item it : p.items) it.row.checked = false;
        p.list.setSelecting(false);
        p.list.refreshRows();
        applyInsets(p);
        configureBar(p);
        selBar.animate().alpha(0f).translationY(Ui.dp(24)).setDuration(200).setInterpolator(Ease.ACCEL_DECEL)
                .withEndAction(() -> selBar.setVisibility(GONE)).start();
    }

    private void toggleChecked(Page p, int pos) {
        Item it = p.items.get(pos);
        if (!it.selectable()) return;
        it.row.checked = !it.row.checked;
        p.list.refreshRows();
        configureBar(p);
        updateSelBar(p);
    }

    private void selectAll(Page p) {
        boolean all = true;
        for (Item it : p.items) if (it.selectable() && !it.row.checked) { all = false; break; }
        for (Item it : p.items) if (it.selectable()) it.row.checked = !all;
        p.list.refreshRows();
        configureBar(p);
        updateSelBar(p);
    }

    private int selectedCount(Page p) {
        int n = 0;
        for (Item it : p.items) if (it.row.checked) n++;
        return n;
    }

    /** Songs of all ticked rows, in list order, without repeats. */
    private List<Song> selectedSongs(Page p) {
        LinkedHashSet<Song> out = new LinkedHashSet<>();
        for (Item it : p.items) if (it.row.checked) out.addAll(songsOf(it));
        return new ArrayList<>(out);
    }

    private LinearLayout buildSelectionBar(Context c) {
        LinearLayout b = new LinearLayout(c);
        b.setVisibility(GONE);
        b.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(28));
        bg.setColor(Ui.SURFACE);
        b.setBackground(bg);
        b.setElevation(Ui.dp(8));
        b.setPadding(Ui.dpi(6), 0, Ui.dpi(6), 0);
        b.setClickable(true);
        return b;
    }

    private void updateSelBar(Page p) {
        selBar.removeAllViews();
        boolean queue = p.kind == QUEUE, playlist = p.kind == PLAYLIST;
        selAction(Icons.PLAY, "Play", () -> { List<Song> s = selectedSongs(p); exitSelect(); playList(s, 0, null); });
        if (!queue) {
            selAction(LibIcons.PLAY_NEXT, "Next", () -> { List<Song> s = selectedSongs(p); exitSelect(); actions.playNext(s); });
            selAction(LibIcons.ADD_QUEUE, "Queue", () -> { List<Song> s = selectedSongs(p); exitSelect(); actions.addToQueue(s); });
        }
        selAction(LibIcons.ADD_PLAYLIST, "Playlist", () -> { List<Song> s = selectedSongs(p); exitSelect(); actions.addToPlaylist(s); });
        if (queue) selAction(LibIcons.REMOVE, "Remove", () -> removeSelectedFromQueue(p));
        else if (playlist) selAction(LibIcons.REMOVE, "Remove", () -> removeSelectedFromPlaylist(p));
        else selAction(LibIcons.DELETE, "Delete", () -> { List<Song> s = selectedSongs(p); exitSelect(); actions.delete(s); });
        boolean any = selectedCount(p) > 0;
        for (int i = 0; i < selBar.getChildCount(); i++) {
            View v = selBar.getChildAt(i);
            v.setEnabled(any);
            v.setAlpha(any ? 1f : 0.35f);
        }
    }

    private void selAction(int icon, String label, Runnable r) {
        Context c = getContext();
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(24));
        mask.setColor(0xFFFFFFFF);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, mask));
        ImageView i = new ImageView(c);
        i.setImageDrawable(LibIcons.make(c, icon, Ui.TEXT_PRIMARY, 22));
        b.addView(i, new LinearLayout.LayoutParams(Ui.dpi(22), Ui.dpi(22)));
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextColor(Ui.TEXT_SECONDARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setPadding(0, Ui.dpi(3), 0, 0);
        b.addView(t);
        b.setOnClickListener(v -> r.run());
        selBar.addView(b, new LinearLayout.LayoutParams(0, Ui.dpi(56), 1f));
    }

    private void removeSelectedFromQueue(Page p) {
        ArrayList<Integer> idx = new ArrayList<>();
        for (Item it : p.items) if (it.row.checked && it.queueIndex >= 0) idx.add(it.queueIndex);
        exitSelect();
        Collections.sort(idx, Collections.reverseOrder());
        Player pl = Player.get();
        Integer cur = pl.getIndex();
        boolean current = idx.remove(cur);
        for (int i : idx) pl.removeQueueItem(i);
        if (current) pl.removeQueueItem(pl.getIndex());
        actions.toast((idx.size() + (current ? 1 : 0)) + " removed from queue");
    }

    private void removeSelectedFromPlaylist(Page p) {
        Playlist pl = playlistOf(p);
        ArrayList<Integer> idx = new ArrayList<>();
        for (Item it : p.items) if (it.row.checked && it.listIndex >= 0) idx.add(it.listIndex);
        exitSelect();
        if (pl == null) return;
        Collections.sort(idx, Collections.reverseOrder());
        for (int i : idx) PlaylistStore.get(getContext()).removeAt(pl, i);
        actions.toast(idx.size() == 1 ? "Removed from playlist" : idx.size() + " removed from playlist");
    }

    // =====================================================================================
    // Taps and menus
    // =====================================================================================

    private void onClick(Page p, int pos) {
        if (p == null || pos < 0 || pos >= p.items.size()) return;
        if (p.selecting) { toggleChecked(p, pos); return; }
        Item it = p.items.get(pos);
        if (p.kind == SEARCH && it.recent == null) saveRecent(p);
        if (it.click != null) { it.click.run(); return; }
        if (it.queueIndex >= 0) { Player.get().playAt(it.queueIndex); return; }
        if (it.song != null && it.songIndex >= 0) playFrom(p, it.songIndex);
    }

    private void onLongClick(Page p, int pos) {
        if (p == null || pos < 0 || pos >= p.items.size()) return;
        if (p.selecting) { toggleChecked(p, pos); return; }
        Item it = p.items.get(pos);
        if (it.song != null) songMenu(p, it);
        else if (it.folder != null) folderMenu(p, it);
        else if (it.playlist != null) playlistMenu(it.playlist, false);
        else if (it.mix != null) mixMenu(it.mix);
        else if (it.recent != null) recentMenu(p, it.recent);
    }

    private void songMenu(Page p, Item it) {
        Song s = it.song;
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.SONG, s.title, s.artist);
        art.load(s, 160, m::setHeaderArt);
        List<Song> one = Collections.singletonList(s);
        if (p == null || p.kind != QUEUE) {
            m.item(Icons.PLAY, "Play", () -> {
                if (p != null && it.songIndex >= 0) playFrom(p, it.songIndex); else playList(one, 0, null);
            });
        }
        m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(one));
        if (p == null || p.kind != QUEUE) m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(one));
        if (!s.isExternal()) {
            m.item(LibIcons.ADD_PLAYLIST, "Add to playlist", () -> actions.addToPlaylist(one));
            boolean liked = actions.stats().isLiked(s.id);
            m.item(liked ? LibIcons.HEART_FILLED : LibIcons.HEART, liked ? "Remove from Liked songs" : "Like",
                    () -> actions.toggleLike(s));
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
        if (p != null && canSelect(p)) {
            int pos = p.items.indexOf(it);
            m.item(LibIcons.SELECT, "Select", () -> enterSelect(p, pos));
        }
        if (!s.isExternal() && Library.get().folderNode(s.folder) != null && (p == null || p.kind != FOLDER || !s.folder.equals(p.key))) {
            m.item(Icons.FOLDER, "Show folder", () -> showFolderAnimated(s));
        }
        m.divider();
        m.item(LibIcons.INFO, "Song info", () -> actions.showInfo(s));
        if (!s.isExternal()) {
            m.item(LibIcons.SHARE, "Share", () -> actions.share(one));
            m.item(LibIcons.DELETE, "Delete", LibSheet.DANGER, () -> actions.delete(one));
        }
        m.show();
    }

    private void showFolderAnimated(Song s) {
        FolderNode n = Library.get().folderNode(s.folder);
        if (n == null) return;
        Page p = newPage(FOLDER, n.path);
        push(p);
        int i = indexOf(p.songs, s);
        if (i >= 0) for (Item x : p.items) if (x.songIndex == i) { p.list.scrollToRowCentered(p.items.indexOf(x)); break; }
    }

    private void folderMenu(Page p, Item it) {
        FolderNode f = it.folder;
        List<Song> songs = f.allSongs();
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.FOLDER, f.name, count(f.totalSongs()));
        m.item(Icons.PLAY, "Play", () -> playFolder(f));
        m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(songs));
        m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(songs));
        m.item(LibIcons.ADD_PLAYLIST, "Add to playlist", () -> actions.addToPlaylist(songs));
        if (p != null && canSelect(p)) {
            int pos = p.items.indexOf(it);
            m.item(LibIcons.SELECT, "Select", () -> enterSelect(p, pos));
        }
        m.divider();
        m.item(LibIcons.EXCLUDE, "Hide folder", () -> actions.excludeFolder(f.path, f.name));
        m.show();
    }

    private void playlistMenu(Playlist pl, boolean fromPage) {
        List<Song> songs = songsOfPlaylist(pl);
        LibSheet m = new LibSheet(getContext());
        m.header(Icons.PLAYLIST, pl.name(), count(songs.size()) + (pl.phone ? " · on this phone" : ""));
        if (!songs.isEmpty()) art.load(songs.get(0), 160, m::setHeaderArt);
        if (!songs.isEmpty()) {
            m.item(Icons.PLAY, "Play", () -> { playList(songs, 0, null); recordSource(pl.phone ? PHONE_PLAYLIST : PLAYLIST, String.valueOf(pl.id)); });
            m.item(LibIcons.PLAY_NEXT, "Play next", () -> actions.playNext(songs));
            m.item(LibIcons.ADD_QUEUE, "Add to queue", () -> actions.addToQueue(songs));
        }
        if (pl.phone) {
            m.item(LibIcons.ADD_PLAYLIST, "Save to my playlists", () -> actions.saveAs(pl.name(), songs));
        } else {
            m.item(LibIcons.EDIT, "Rename", () -> actions.renamePlaylist(pl));
            if (!songs.isEmpty()) m.item(LibIcons.EXPORT, "Export as M3U file", () -> actions.exportPlaylist(pl.name(), pl.id));
            m.divider();
            m.item(LibIcons.DELETE, "Delete playlist", LibSheet.DANGER, () -> actions.deletePlaylist(pl, () -> {
                Page t = top();
                if (fromPage && t != null && t.kind == PLAYLIST) back();
            }));
        }
        m.show();
    }

    private void mixMenu(MixBuilder.Mix mix) {
        List<Song> songs = Library.get().songs(mix.songIds);
        LibSheet m = new LibSheet(getContext());
        m.header(LibIcons.MIX, mix.name, count(songs.size()) + " · suggested");
        if (!songs.isEmpty()) art.load(songs.get(0), 160, m::setHeaderArt);
        m.item(Icons.PLAY, "Play", () -> { playList(songs, 0, null); recordSource(MIX, mix.key); });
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

    private void sortMenu(Page p, String cat, int def) {
        int by = sortBy(cat, def);
        boolean rev = sortRev(cat);
        int[] options = {Sort.BY_TITLE, Sort.BY_ARTIST, Sort.BY_ALBUM, Sort.BY_YEAR, Sort.BY_DATE_ADDED,
                Sort.BY_DURATION, Sort.BY_TRACK, Sort.BY_PLAY_COUNT, Sort.BY_FILE_NAME};
        LibSheet m = new LibSheet(getContext());
        m.title("Sort by");
        for (int o : options) {
            m.choice(Sort.LABELS[o], o == by, null, () -> {
                setSort(cat, o, o == by ? !rev : rev);
                build(p);
                p.list.scrollToTop();
            });
        }
        m.divider();
        m.choice("Reverse order", rev, null, () -> { setSort(cat, by, !rev); build(p); p.list.scrollToTop(); });
        m.show();
    }

    // =====================================================================================
    // Playing
    // =====================================================================================

    private void playFrom(Page p, int songIndex) {
        if (p.kind == QUEUE) { Player.get().playAt(songIndex); return; }
        if (p.songs.isEmpty()) return;
        Player.get().play(new ArrayList<>(p.songs), Math.max(0, Math.min(songIndex, p.songs.size() - 1)), p.category);
        if (p.kind == SEARCH || p.kind == ADHOC) {
            adhocSource = new ArrayList<>(p.songs);
            adhocTitle = p.kind == SEARCH ? "Search: " + p.field.getText().toString().trim() : p.title;
            recordSource(ADHOC, null);
        } else {
            recordSource(p.kind, p.key);
        }
    }

    private void playList(List<Song> songs, int index, String title) {
        if (songs.isEmpty()) return;
        Player.get().play(new ArrayList<>(songs), index, Player.CATEGORY_ALBUM);
        adhocSource = new ArrayList<>(songs);
        adhocTitle = title == null ? "Now playing" : title;
        recordSource(ADHOC, null);
    }

    private void playFolder(FolderNode f) {
        List<Song> all = f.allSongs();
        if (all.isEmpty()) return;
        Player.get().play(new ArrayList<>(all), 0, Player.CATEGORY_FOLDER);
        recordSource(FOLDER, f.path);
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
            case PLAYLISTS: buildPlaylists(p); break;
            case PLAYLIST: buildPlaylist(p); break;
            case PHONE_PLAYLIST: buildPhonePlaylist(p); break;
            case MIX: buildMix(p); break;
            case QUEUE: buildQueue(p); break;
            case SEARCH: buildSearch(p); break;
            case SETTINGS: buildSettings(p); break;
            case ADHOC: buildAdhoc(p); break;
            default: break;
        }
        if (p.selecting) {
            // a rebuild drops ticks; leave select mode rather than act on stale rows
            p.selecting = false;
            p.list.setSelecting(false);
            if (p == top()) {
                selBar.setVisibility(GONE);
                applyInsets(p);
            }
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

    private void buildHome(Page p) {
        p.title = "Library";
        if (p.home == null) {
            p.home = new LibHomeHeader(getContext());
            p.home.setOnSearch(() -> push(newPage(SEARCH, null)));
            p.list.setHeaderView(p.home);
        }
        LibHomeHeader h = p.home;
        Library lib = Library.get();
        Context c = getContext();
        h.clearTiles();
        if (!Library.hasPermission(c)) {
            h.setSubtitle(null);
            h.setMessage(Icons.LIBRARY, "Allow access to your music",
                    "The player needs permission to find the songs on this phone.", "Allow access", actions::askPermission);
            return;
        }
        if (!MusicFolders.isChosen(c)) {
            h.setSubtitle(null);
            h.setFooter(null, null);
            h.setMessage(Icons.FOLDER, "Choose your music folder",
                    "Pick the folder that holds your songs. Only songs inside it show up here.", "Choose folder",
                    actions::pickMusicFolder);
            return;
        }
        if (!lib.isLoaded()) {
            h.setSubtitle(null);
            h.setMessage(-1, "Finding your music…", null, null, null);
            return;
        }
        ArrayList<String> labels = new ArrayList<>();
        for (String f : MusicFolders.get(c)) labels.add(MusicFolders.label(f));
        h.setFooter("Music folders · " + android.text.TextUtils.join(", ", labels), () -> push(newPage(SETTINGS, null)));
        if (lib.songs().isEmpty()) {
            h.setSubtitle(null);
            String msg = lib.hiddenCount() > 0
                    ? lib.hiddenCount() + " songs are hidden by Library settings."
                    : "Your music folders have no songs yet. Add another folder, or copy songs into them.";
            h.setMessage(Icons.SONG, "No music found", msg, "Music folders", () -> push(newPage(SETTINGS, null)));
            return;
        }
        h.setMessage(0, null, null, null, null);
        h.setSubtitle(count(lib.songs().size()) + " · " + totalTime(lib.songs()));

        List<Song> recent = recentSongs();
        ArrayList<LibHomeHeader.Card> cards = new ArrayList<>();
        for (int i = 0; i < recent.size() && i < 12; i++) {
            Song s = recent.get(i);
            int idx = i;
            Item it = new Item();
            it.song = s;
            cards.add(new LibHomeHeader.Card(s.title, s.artist, s, () -> {
                Player.get().play(new ArrayList<>(recent), idx, Player.CATEGORY_ALBUM);
                recordSource(RECENT, null);
            }, () -> songMenu(null, it)));
        }
        h.setStrip(cards, (key, size, cb) -> art.load((Song) key, size, cb::accept));

        Stats st = actions.stats();
        h.addTile(LibIcons.RECENT_ADDED, "Recently added", String.valueOf(recent.size()), () -> push(newPage(RECENT, null)));
        h.addTile(Icons.SONG, "All songs", String.valueOf(lib.songs().size()), () -> push(newPage(ALL_SONGS, null)));
        int lists = PlaylistStore.get(c).all().size();
        h.addTile(Icons.PLAYLIST, "Playlists", lists == 0 ? "" : String.valueOf(lists), () -> push(newPage(PLAYLISTS, null)));
        int liked = lib.songs(st.liked()).size();
        h.addTile(LibIcons.HEART, "Liked songs", liked == 0 ? "" : String.valueOf(liked), () -> push(newPage(LIKED, null)));
        FolderNode root = lib.folderRoot();
        int folders = lib.folders().size();
        if (root != null) h.addTile(Icons.FOLDER, "Folders", String.valueOf(folders),
                () -> push(newPage(FOLDER, null)));
        h.addTile(LibIcons.MOST_PLAYED, "Most played", "", () -> push(newPage(MOST, null)));
        h.addTile(LibIcons.HISTORY, "Recently played", "", () -> push(newPage(RECENT_PLAYED, null)));
        int q = Player.get().getQueue().size();
        h.addTile(Icons.QUEUE, "Queue", q == 0 ? "" : String.valueOf(q), () -> push(newPage(QUEUE, null)));
        h.finishTiles();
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
            p.list.setHeaderView(p.header);
        }
        p.header.set(title, info);
        p.header.clearButtons();
        p.list.getTopBar().setTitle(title);
        return p.header;
    }

    private void playButton(Page p) {
        if (!p.songs.isEmpty()) p.header.addButton(Icons.PLAY, "Play", true, () -> playFrom(p, 0));
    }

    private Item songItem(Page p, Song s, String meta) {
        Row r = new Row(s.title, s.artist, meta != null ? meta : formatTime(s.duration), Row.TRACK, s);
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
        List<Song> all = Library.get().songs();
        int by = sortBy("songs", Sort.BY_TITLE);
        List<Song> sorted = Sort.sorted(all, Sort.songs(by, actions.stats()), sortRev("songs"));
        header(p, "All songs", count(all.size()) + " · " + totalTime(all));
        for (Song s : sorted) decorate(songItem(p, s, metaFor(s, by)).row, s, by);
        p.list.setFastScrollMode(fastModeFor(by));
        playButton(p);
        if (all.isEmpty()) p.list.setEmpty(Icons.SONG, "No songs", "Songs on this phone show up here.", null, null);
    }

    private void buildRecent(Page p) {
        List<Song> list = recentSongs();
        header(p, "Recently added", count(list.size()));
        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0);
        long today = cal.getTimeInMillis();
        String last = null;
        for (Song s : list) {
            long t = s.dateAdded * 1000;
            String group = t >= today ? "Today" : t >= today - 6 * DateUtils.DAY_IN_MILLIS ? "This week"
                    : t >= now - 30 * DateUtils.DAY_IN_MILLIS ? "This month" : "Earlier";
            if (!group.equals(last)) { headerRow(p, group); last = group; }
            songItem(p, s, null).row.scrollLabel = group.equals("Earlier") ? shortDate(t) : group;
        }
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
            int by = sortBy("folder", Sort.BY_FILE_NAME);
                p.list.setFastScrollMode(fastModeFor(by));
            for (Song s : Sort.sorted(n.songs, Sort.songs(by, actions.stats()), sortRev("folder")))
                decorate(songItem(p, s, metaFor(s, by)).row, s, by);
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

        loadPhoneLists();
        if (!phoneLists.isEmpty()) {
            headerRow(p, "On this phone");
            for (Playlist pl : phoneLists) playlistItem(p, pl, PHONE_PLAYLIST);
        }
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        p.header.setInfo(mine.isEmpty() ? null : PlaylistStore.count(mine.size()));
        p.header.addButton(LibIcons.PLUS, "New playlist", true, () -> actions.newPlaylist(null, this::openPlaylist));
        if (mine.isEmpty() && mixes.isEmpty() && phoneLists.isEmpty()) {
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

    private void loadPhoneLists() {
        Library lib = Library.get();
        if (phoneListsLoading || phoneListsVersion == lib.version() || !Library.hasPermission(getContext())) return;
        phoneListsLoading = true;
        int v = lib.version();
        Context app = getContext().getApplicationContext();
        new Thread(() -> {
            List<Playlist> got = PhonePlaylists.read(app);
            main.post(() -> {
                phoneListsLoading = false;
                phoneListsVersion = v;
                boolean changed = got.size() != phoneLists.size() || !got.isEmpty();
                phoneLists = got;
                if (changed) rebuild(PLAYLISTS, PHONE_PLAYLIST);
            });
        }, "phone-playlists").start();
    }

    private Playlist playlistOf(Page p) {
        if (p.key == null) return null;
        long id;
        try { id = Long.parseLong(p.key); } catch (NumberFormatException e) { return null; }
        if (p.kind == PLAYLIST) return PlaylistStore.get(getContext()).get(id);
        if (p.kind == PHONE_PLAYLIST) for (Playlist pl : phoneLists) if (pl.id == id) return pl;
        return null;
    }

    private List<Song> songsOfPlaylist(Playlist pl) { return Library.get().songs(pl.songIds()); }

    /** Songs of a user playlist by id, or null (for M3U export). */
    List<Song> songsOfPlaylistId(long id) {
        Playlist pl = PlaylistStore.get(getContext()).get(id);
        return pl == null ? null : songsOfPlaylist(pl);
    }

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

    private void buildPhonePlaylist(Page p) {
        Playlist pl = playlistOf(p);
        if (pl == null) {
            header(p, "Playlist", null);
            p.list.setEmpty(Icons.PLAYLIST, "This playlist is gone", null, null, null);
            return;
        }
        List<Song> songs = songsOfPlaylist(pl);
        LibPageHeader h = header(p, pl.name(), songs.isEmpty() ? "On this phone" : count(songs.size()) + " · " + totalTime(songs) + " · on this phone");
        for (Song s : songs) songItem(p, s, null);
        p.list.setFastScrollMode(LibraryListView.FAST_THUMB);
        playButton(p);
        if (!songs.isEmpty()) h.addButton(LibIcons.ADD_PLAYLIST, "Save to my playlists", false, () -> actions.saveAs(pl.name(), songs));
        if (songs.isEmpty()) p.list.setEmpty(Icons.PLAYLIST, "No songs here", "Its songs are not on this phone.", null, null);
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
            Row r = new Row(s.title, s.artist, formatTime(s.duration), Row.TRACK, s);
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
        p.list.setTopBarVisible(false, Ui.dpi(72));
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dpi(8), topInset + Ui.dpi(8), Ui.dpi(12), Ui.dpi(8));
        bar.setBackgroundColor(0xFF0A0A0A);
        ImageView backB = iconButton(c, Icons.BACK, "Back");
        backB.setOnClickListener(v -> back());
        bar.addView(backB, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        FrameLayout pill = new FrameLayout(c);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(24));
        bg.setColor(Ui.SURFACE);
        pill.setBackground(bg);
        EditText f = new EditText(c);
        f.setHint("Search songs, folders, playlists");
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
        clear.setVisibility(GONE);
        clear.setOnClickListener(v -> { f.setText(""); focusSearch(p, 0); });
        pill.addView(clear, new FrameLayout.LayoutParams(Ui.dpi(44), Ui.dpi(44), Gravity.END | Gravity.CENTER_VERTICAL));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, Ui.dpi(48), 1f);
        plp.leftMargin = Ui.dpi(4);
        bar.addView(pill, plp);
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
            if (id == EditorInfo.IME_ACTION_SEARCH) { saveRecent(p); hideKeyboard(); return true; }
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
            if (recent.isEmpty()) p.list.setEmpty(Icons.SEARCH, "Search your music", "Find songs, folders and playlists.", null, null);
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
            p.field.requestFocus();
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(p.field, InputMethodManager.SHOW_IMPLICIT);
        }, delay);
    }

    private void hideKeyboard() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null && getWindowToken() != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        Page t = top();
        if (t != null && t.field != null) t.field.clearFocus();
    }

    // ---------------- settings ----------------

    private void buildSettings(Page p) {
        Context c = getContext();
        header(p, "Library settings", null);
        p.list.setFastScrollMode(LibraryListView.FAST_NONE);
        headerRow(p, "Music folders");
        for (String path : MusicFolders.get(c)) {
            Row r = new Row(MusicFolders.label(path), path, null, Row.ALBUM, null);
            r.style = Row.SMALL;
            r.icon = Icons.FOLDER;
            Item it = new Item();
            it.row = r;
            it.click = () -> actions.removeMusicFolder(path);
            p.items.add(it);
        }
        settingRow(p, LibIcons.PLUS, "Add music folder", "Pick a folder with the system picker", actions::pickMusicFolder);
        headerRow(p, "Songs");
        int min = Prefs.integer(c, Prefs.MIN_SONG_MS, 30000);
        settingRow(p, LibIcons.TIMER, "Hide short songs", min <= 0 ? "Off" : "Under " + seconds(min), () -> {
            LibSheet m = new LibSheet(c);
            m.title("Hide songs shorter than");
            int[] opts = {0, 10000, 30000, 60000, 120000};
            for (int o : opts) m.choice(o == 0 ? "Don't hide" : seconds(o), o == min, null, () -> {
                Prefs.get(c).edit().putInt(Prefs.MIN_SONG_MS, o).apply();
                Library.get().reload(c, null);
                build(p);
            });
            m.show();
        });
        Library lib = Library.get();
        settingRow(p, LibIcons.RESCAN, "Scan for new music", lib.isLoaded() ? count(lib.songs().size())
                + (lib.hiddenCount() > 0 ? " · " + lib.hiddenCount() + " hidden" : "") : "", () ->
                Library.get().reload(c, () -> actions.toast(Library.get().songs().size() + " songs found")));
        headerRow(p, "Hidden folders");
        Set<String> ex = Prefs.get(c).getStringSet(Prefs.EXCLUDED_FOLDERS, Collections.emptySet());
        ArrayList<String> sorted = new ArrayList<>(ex);
        Collections.sort(sorted);
        for (String path : sorted) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            Row r = new Row(name, shortPath(path), null, Row.ALBUM, null);
            r.style = Row.SMALL;
            r.icon = LibIcons.EXCLUDE;
            Item it = new Item();
            it.row = r;
            it.click = () -> LibSheet.confirm(c, "Show “" + name + "” again?",
                    "Its songs come back to the library.", "Show again", false, () -> actions.includeFolder(path));
            p.items.add(it);
        }
        if (sorted.isEmpty()) {
            Row r = new Row("None", "Long-press a folder and tap Hide folder", null, Row.ALBUM, null);
            r.style = Row.TEXT_ONLY;
            Item it = new Item();
            it.row = r;
            it.click = () -> { };
            p.items.add(it);
        }
    }

    private void settingRow(Page p, int icon, String title, String value, Runnable click) {
        Row r = new Row(title, value, null, Row.ALBUM, null);
        r.style = Row.SMALL;
        r.icon = icon;
        Item it = new Item();
        it.row = r;
        it.click = click;
        p.items.add(it);
    }

    // =====================================================================================
    // Sorting
    // =====================================================================================

    private int sortBy(String cat, int def) { return prefs().getInt("sort_" + cat, def); }

    private boolean sortRev(String cat) { return prefs().getBoolean("sort_" + cat + "_rev", false); }

    private void setSort(String cat, int by, boolean rev) {
        prefs().edit().putInt("sort_" + cat, by).putBoolean("sort_" + cat + "_rev", rev).apply();
    }

    /** Meta line for a song in a list sorted by `by` (shows what the list is sorted on when it is not obvious). */
    private String metaFor(Song s, int by) {
        switch (by) {
            case Sort.BY_ALBUM: return s.album + " · " + formatTime(s.duration);
            case Sort.BY_YEAR: return (s.year > 0 ? s.year + " · " : "") + formatTime(s.duration);
            case Sort.BY_DATE_ADDED: return shortDate(s.dateAdded * 1000) + " · " + formatTime(s.duration);
            case Sort.BY_PLAY_COUNT: {
                int n = actions.stats().count(s.id);
                return (n == 0 ? "Not played" : n + (n == 1 ? " play" : " plays")) + " · " + formatTime(s.duration);
            }
            case Sort.BY_FILE_NAME: return s.fileName();
            case Sort.BY_TRACK: return (s.track > 0 ? "Track " + s.track + " · " : "") + formatTime(s.duration);
            default: return formatTime(s.duration);
        }
    }

    /** Tells the fast scroller what the row is sorted on: a letter key for text sorts, a label for the others. */
    private void decorate(Row r, Song s, int by) {
        switch (by) {
            case Sort.BY_ARTIST: r.sortKey = s.artist; break;
            case Sort.BY_ALBUM: r.sortKey = s.album; break;
            case Sort.BY_FILE_NAME: r.sortKey = s.fileName(); break;
            case Sort.BY_YEAR: r.scrollLabel = s.year > 0 ? String.valueOf(s.year) : "?"; break;
            case Sort.BY_DATE_ADDED: r.scrollLabel = shortDate(s.dateAdded * 1000); break;
            case Sort.BY_DURATION: r.scrollLabel = formatTime(s.duration); break;
            case Sort.BY_TRACK: r.scrollLabel = s.track > 0 ? String.valueOf(s.track) : "?"; break;
            case Sort.BY_PLAY_COUNT: r.scrollLabel = String.valueOf(actions.stats().count(s.id)); break;
            default: break;
        }
    }

    /** Letter bar for text sorts, plain thumb (with the sort value as popup) for the others. */
    private static int fastModeFor(int by) {
        return by == Sort.BY_TITLE || by == Sort.BY_ARTIST || by == Sort.BY_ALBUM || by == Sort.BY_FILE_NAME
                ? LibraryListView.FAST_AUTO : LibraryListView.FAST_THUMB;
    }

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
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(0xFFFFFFFF);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, mask));
        return b;
    }

    private static int indexOf(List<Song> songs, Song s) {
        if (s == null) return -1;
        for (int i = 0; i < songs.size(); i++) if (songs.get(i).id == s.id) return i;
        return -1;
    }

    private static String count(int n) { return n + (n == 1 ? " song" : " songs"); }

    private static String seconds(int ms) {
        int s = ms / 1000;
        return s >= 60 && s % 60 == 0 ? (s / 60) + " min" : s + " s";
    }

    private static String shortPath(String path) {
        String p = path;
        if (p.startsWith("/storage/emulated/0")) p = "Phone" + p.substring("/storage/emulated/0".length());
        return p;
    }

    private static String shortDate(long ms) {
        return new java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new java.util.Date(ms));
    }

    /** "1 h 20 min" or "45 min" for a list of songs. */
    static String totalTime(List<Song> songs) {
        long ms = 0;
        for (Song s : songs) ms += Math.max(0, s.duration);
        long min = Math.round(ms / 60000.0);
        if (min < 60) return Math.max(min, ms > 0 ? 1 : 0) + " min";
        return (min / 60) + " h " + (min % 60) + " min";
    }

    /** m:ss or h:mm:ss. */
    public static String formatTime(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }
}
