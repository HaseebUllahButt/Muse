package dev.player;

import android.content.Context;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

import dev.player.library.Album;
import dev.player.library.ArtLoader;
import dev.player.library.Artist;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.library.Sort;
import dev.player.playback.Player;
import dev.player.ui.Icons;
import dev.player.ui.LibraryListView;
import dev.player.ui.LibraryListView.Row;
import dev.player.ui.PageTransitions;

/** The library: a stack of list pages with zoom transitions between them. */
public class LibraryPages extends FrameLayout {

    /** One list page and what a row tap does. */
    private static final class Page {
        final LibraryListView view;
        final List<Song> songs; // non-null for song lists
        final int category;
        final Runnable[] onClick;
        Page(LibraryListView view, List<Song> songs, int category, Runnable[] onClick) {
            this.view = view; this.songs = songs; this.category = category; this.onClick = onClick;
        }
    }

    private final ArrayList<Page> stack = new ArrayList<>();
    private final ArtLoader art;
    private int topInset, bottomInset, bottomReserve;
    private boolean animating;

    public LibraryPages(Context c) {
        super(c);
        art = ArtLoader.get(c);
    }

    /** Sets the status bar and nav bar space and the space kept clear for the nav card. */
    public void setInsets(int top, int bottom, int reserve) {
        topInset = top; bottomInset = bottom; bottomReserve = reserve;
        for (Page p : stack) applyInsets(p.view);
    }

    /** Shows the home page (categories) with no animation. */
    public void showHome() {
        removeAllViews();
        stack.clear();
        Page home = homePage();
        stack.add(home);
        addView(home.view);
    }

    /** Opens the album or folder list that the current song came from, with no animation. */
    public void showSource() {
        Player p = Player.get();
        Song cur = p.getCurrent();
        if (cur == null) { showHome(); return; }
        if (p.getCategory() == Player.CATEGORY_FOLDER) showFolderOf(cur); else showAlbumOf(cur);
    }

    /** Opens the album of s on top of the home page, with no animation. */
    public void showAlbumOf(Song s) {
        showHome();
        Album a = Library.get().albumOf(s);
        if (a != null) showOnTop(songPage(a.title, a.artist, a.songs, Player.CATEGORY_ALBUM, true), s);
    }

    /** Opens the folder of s on top of the home page, with no animation. */
    public void showFolderOf(Song s) {
        showHome();
        Folder f = Library.get().folderOf(s);
        if (f != null) showOnTop(songPage(f.name, f.path, f.songs, Player.CATEGORY_FOLDER, false), s);
    }

    /** Opens the play queue on top of the home page, with no animation. */
    public void showQueue() {
        showHome();
        showOnTop(queuePage(), Player.get().getCurrent());
    }

    private void showOnTop(Page page, Song scrollTo) {
        removeAllViews();
        stack.add(page);
        addView(page.view);
        int i = scrollTo == null ? -1 : indexOf(page.songs, scrollTo);
        if (i >= 0) page.view.scrollToRow(i);
    }

    /** Goes back one page; returns false when already on the home page. */
    public boolean back() {
        if (stack.size() <= 1) return false;
        if (animating) return true;
        Page from = stack.remove(stack.size() - 1);
        Page to = stack.get(stack.size() - 1);
        animating = true;
        PageTransitions.back(this, from.view, to.view, () -> animating = false);
        return true;
    }

    /** Marks the playing song in every open song list. */
    public void setNowPlaying(Song s) {
        for (Page p : stack) p.view.setNowPlaying(s == null ? null : s.id);
    }

    /** Rebuilds the home page after the library finishes loading. */
    public void refresh() {
        if (stack.size() <= 1) showHome();
    }

    // ---------------- pages ----------------

    private Page homePage() {
        Library lib = Library.get();
        List<Row> rows = new ArrayList<>();
        List<Runnable> clicks = new ArrayList<>();
        addHome(rows, clicks, "All songs", lib.songs().size() + " songs", Icons.SONG,
                () -> push(songPage("All songs", null, Sort.sorted(lib.songs(), Sort.TITLE, false), Player.CATEGORY_ALBUM, false)));
        addHome(rows, clicks, "Albums", lib.albums().size() + " albums", Icons.ALBUM, () -> push(albumsPage()));
        addHome(rows, clicks, "Artists", lib.artists().size() + " artists", Icons.ARTIST, () -> push(artistsPage()));
        addHome(rows, clicks, "Folders", lib.folders().size() + " folders", Icons.FOLDER, () -> push(foldersPage()));
        addHome(rows, clicks, "Recently added", null, Icons.SONG,
                () -> push(songPage("Recently added", null, Sort.sorted(lib.songs(), Sort.DATE_ADDED, false), Player.CATEGORY_ALBUM, false)));
        addHome(rows, clicks, "Queue", null, Icons.QUEUE, () -> push(queuePage()));
        LibraryListView v = makeList("Library", lib.isLoaded() ? null : "Loading…");
        v.setFastScrollMode(LibraryListView.FAST_THUMB);
        v.setRows(rows);
        return new Page(v, null, 0, clicks.toArray(new Runnable[0]));
    }

    private static void addHome(List<Row> rows, List<Runnable> clicks, String title, String sub, int icon, Runnable r) {
        Row row = new Row(title, sub, null, Row.ALBUM, null);
        row.style = Row.SMALL;
        row.icon = icon;
        rows.add(row);
        clicks.add(r);
    }

    private Page albumsPage() {
        List<Album> albums = Sort.sorted(Library.get().albums(), Sort.ALBUM_TITLE, false);
        List<Row> rows = new ArrayList<>();
        Runnable[] clicks = new Runnable[albums.size()];
        for (int i = 0; i < albums.size(); i++) {
            Album a = albums.get(i);
            Song first = a.songs.isEmpty() ? null : a.songs.get(0);
            rows.add(new Row(a.title, a.artist, count(a.songs.size()) + (a.year > 0 ? " · " + a.year : ""), Row.ALBUM, first));
            clicks[i] = () -> push(songPage(a.title, a.artist, a.songs, Player.CATEGORY_ALBUM, true));
        }
        LibraryListView v = makeList("Albums", albums.size() + " albums");
        v.setRows(rows);
        return new Page(v, null, 0, clicks);
    }

    private Page artistsPage() {
        List<Artist> artists = Sort.sorted(Library.get().artists(), Sort.ARTIST_NAME, false);
        List<Row> rows = new ArrayList<>();
        Runnable[] clicks = new Runnable[artists.size()];
        for (int i = 0; i < artists.size(); i++) {
            Artist a = artists.get(i);
            Song first = a.songs.isEmpty() ? null : a.songs.get(0);
            rows.add(new Row(a.name, a.albums.size() + (a.albums.size() == 1 ? " album" : " albums"),
                    count(a.songs.size()), Row.CIRCLE, first));
            clicks[i] = () -> push(songPage(a.name, null, Sort.sorted(a.songs, Sort.ALBUM, false), Player.CATEGORY_ALBUM, false));
        }
        LibraryListView v = makeList("Artists", artists.size() + " artists");
        v.setRows(rows);
        return new Page(v, null, 0, clicks);
    }

    private Page foldersPage() {
        List<Folder> folders = Sort.sorted(Library.get().folders(), Sort.FOLDER_NAME, false);
        List<Row> rows = new ArrayList<>();
        Runnable[] clicks = new Runnable[folders.size()];
        for (int i = 0; i < folders.size(); i++) {
            Folder f = folders.get(i);
            Row r = new Row(f.name, f.path, count(f.songs.size()), Row.ALBUM, null);
            r.icon = Icons.FOLDER;
            r.style = Row.SMALL;
            rows.add(r);
            clicks[i] = () -> push(songPage(f.name, f.path, f.songs, Player.CATEGORY_FOLDER, false));
        }
        LibraryListView v = makeList("Folders", folders.size() + " folders");
        v.setRows(rows);
        return new Page(v, null, 0, clicks);
    }

    private Page queuePage() {
        Player p = Player.get();
        return songPage("Queue", null, new ArrayList<>(p.getQueue()), -1, false);
    }

    /** A list of songs; tapping one plays the list from there. category -1 = the queue itself. */
    private Page songPage(String title, String sub, List<Song> songs, int category, boolean trackNumbers) {
        List<Row> rows = new ArrayList<>();
        for (Song s : songs) {
            Row r = new Row(s.title, s.artist, formatTime(s.duration), Row.TRACK, s);
            r.id = s.id;
            if (trackNumbers && s.track > 0) r.trackNo = s.track;
            rows.add(r);
        }
        LibraryListView v = makeList(title, sub != null ? sub : count(songs.size()));
        v.setRows(rows);
        Song cur = Player.get().getCurrent();
        v.setNowPlaying(cur == null ? null : cur.id);
        Runnable[] clicks = new Runnable[songs.size()];
        for (int i = 0; i < songs.size(); i++) {
            final int idx = i;
            clicks[i] = category < 0
                    ? () -> Player.get().playAt(idx)
                    : () -> Player.get().play(songs, idx, category);
        }
        return new Page(v, songs, category, clicks);
    }

    private LibraryListView makeList(String title, String sub) {
        LibraryListView v = new LibraryListView(getContext());
        v.setTitle(title, sub);
        v.setArtLoader((key, size, cb) -> {
            if (key instanceof Song) art.load((Song) key, size, cb::accept);
            else cb.accept(null);
        });
        applyInsets(v);
        v.setListener(new LibraryListView.Listener() {
            @Override public void onRowClick(int pos, Row row) {
                Page p = pageOf(v);
                if (p != null && pos >= 0 && pos < p.onClick.length) p.onClick[pos].run();
            }
            @Override public void onRowLongClick(int pos, Row row) { }
        });
        return v;
    }

    private void applyInsets(LibraryListView v) {
        v.setInsets(topInset, bottomInset);
        v.setBottomReserve(bottomReserve);
    }

    private Page pageOf(LibraryListView v) {
        for (Page p : stack) if (p.view == v) return p;
        return null;
    }

    private void push(Page page) {
        if (animating) return;
        Page from = stack.get(stack.size() - 1);
        stack.add(page);
        animating = true;
        PageTransitions.forward(this, from.view, page.view, () -> animating = false);
    }

    private static int indexOf(List<Song> songs, Song s) {
        for (int i = 0; i < songs.size(); i++) if (songs.get(i).id == s.id) return i;
        return -1;
    }

    private static String count(int n) { return n + (n == 1 ? " song" : " songs"); }

    /** m:ss or h:mm:ss. */
    public static String formatTime(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec);
    }
}
