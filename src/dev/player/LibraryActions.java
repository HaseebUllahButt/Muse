package dev.player;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import dev.player.library.Library;
import dev.player.library.MusicFolders;
import dev.player.library.Song;
import dev.player.library.Stats;
import dev.player.playback.Player;
import dev.player.playlists.Playlist;
import dev.player.playlists.PlaylistStore;
import dev.player.ui.Icons;
import dev.player.ui.LibIcons;
import dev.player.ui.LibSheet;
import dev.player.ui.Ui;

/** What the library's menus do: queue edits, playlists, likes, instant delete with Undo, music folders. */
final class LibraryActions {
    private static final String TAG = "LibraryActions";
    static final int REQ_PERMS = 1;
    private static final long UNDO_MS = 4000;

    private static WeakReference<LibraryPages> owner = new WeakReference<>(null);
    /** Leftovers are from a run that ended early. A screen rebuild in this run must not cut a live Undo short. */
    private static boolean leftoversChecked;

    private final Context c;
    private final LibraryPages pages;
    private final Handler main = new Handler(Looper.getMainLooper());
    private PopupWindow undoBar;
    private Runnable pendingCommit;

    LibraryActions(LibraryPages pages) {
        this.pages = pages;
        this.c = pages.getContext();
        owner = new WeakReference<>(pages);
        commitLeftovers();
    }

    private Player player() { return Player.get(); }
    Stats stats() { return Stats.get(c); }
    PlaylistStore store() { return PlaylistStore.get(c); }

    // ---------------- queue ----------------

    /** Inserts songs right after the current one, keeping their order. */
    void playNext(List<Song> songs) {
        if (songs.isEmpty()) return;
        for (int i = songs.size() - 1; i >= 0; i--) player().playNext(songs.get(i));
        toast(songs.size() == 1 ? "Plays next" : songs.size() + " songs play next");
    }

    /** Appends songs at the end of the queue. */
    void addToQueue(List<Song> songs) {
        if (songs.isEmpty()) return;
        Player p = player();
        for (Song s : songs) {
            boolean empty = p.getQueue().isEmpty();
            p.playNext(s);
            if (!empty) p.moveQueueItem(p.getIndex() + 1, p.getQueue().size() - 1);
        }
        toast(songs.size() == 1 ? "Added to queue" : songs.size() + " songs added to queue");
    }

    /** Removes every song but the one playing. */
    void clearQueue() {
        Player p = player();
        int n = p.getQueue().size();
        if (n <= 1) return;
        for (int i = n - 1; i >= 0; i--) if (i != p.getIndex()) p.removeQueueItem(i);
        toast("Queue cleared");
    }

    // ---------------- playlists ----------------

    /** Sheet: pick a playlist (or make a new one) and add the songs to it. */
    void addToPlaylist(List<Song> songs) {
        List<Song> list = library(songs);
        if (list.isEmpty()) { toast("These songs can't be added"); return; }
        LibSheet s = new LibSheet(c);
        s.title(list.size() == 1 ? "Add to playlist" : "Add " + list.size() + " songs to playlist");
        s.item(LibIcons.PLUS, "New playlist", () -> newPlaylist(list, null));
        for (Playlist p : store().all()) {
            s.item(Icons.PLAYLIST, p.name(), () -> {
                int added = store().add(p, list);
                if (added == 0) toast("Already in " + p.name());
                else toast((added == 1 ? "Added to " : added + " songs added to ") + p.name());
            });
        }
        s.show();
    }

    /** Asks for a name and makes a playlist with these songs (may be empty); after gets it. */
    void newPlaylist(List<Song> songs, Consumer<Playlist> after) {
        String suggest = store().uniqueName("Playlist " + (store().all().size() + 1));
        LibSheet.input(c, "New playlist", suggest, "Create", name -> {
            Playlist p = store().create(name);
            if (songs != null && !songs.isEmpty()) store().add(p, library(songs));
            toast("Created " + p.name());
            if (after != null) after.accept(p);
        });
    }

    void renamePlaylist(Playlist p) {
        LibSheet.input(c, "Rename playlist", p.name(), "Rename", name -> store().rename(p, name));
    }

    void deletePlaylist(Playlist p, Runnable after) {
        LibSheet.confirm(c, "Delete “" + p.name() + "”?", "The playlist is removed. Your songs stay on the phone.",
                "Delete", true, () -> {
                    store().delete(p);
                    toast("Playlist deleted");
                    if (after != null) after.run();
                });
    }

    /** Saves songs as a new playlist under a given name (no questions). */
    Playlist saveAs(String name, List<Song> songs) {
        Playlist p = store().create(name);
        store().setSongs(p, library(songs));
        toast("Saved as " + p.name());
        return p;
    }

    // ---------------- likes ----------------

    void toggleLike(Song s) {
        if (s.isExternal()) return;
        boolean now = !stats().isLiked(s.id);
        stats().setLiked(s.id, now);
        toast(now ? "Added to Liked songs" : "Removed from Liked songs");
    }

    // ---------------- delete (instant, with Undo) ----------------

    /**
     * Deletes at once, no question. The files move to the app's trash and the songs leave the library, queue and
     * lists; an Undo bar stays for 4 s, then the files and their MediaStore rows are removed for good. The first
     * time, Android's "All files access" screen opens instead, since deleting without a prompt needs it.
     */
    void delete(List<Song> songs) {
        List<Song> list = library(songs);
        if (list.isEmpty()) { toast("This song can't be deleted here"); return; }
        if (!Compat.allFiles(c)) {
            if (!Compat.R) {
                Activity a = activity();
                toast("Allow storage access once, then deleting is instant");
                if (a != null) a.requestPermissions(new String[] {android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 73);
                return;
            }
            toast("Allow “All files access” once, then deleting is instant");
            try {
                c.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.fromParts("package", c.getPackageName(), null)));
            } catch (RuntimeException e) {
                try { c.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); } catch (RuntimeException ignored) { }
            }
            return;
        }
        if (pendingCommit != null) { main.removeCallbacks(pendingCommit); pendingCommit.run(); }

        ArrayList<String[]> moved = new ArrayList<>(); // {id, original, trash or ""}
        HashSet<Long> ids = new HashSet<>();
        for (Song s : list) {
            File f = new File(s.path);
            File trashDir = trashDirFor(s.path);
            File t = trashDir == null ? null : new File(trashDir, s.id + "_" + f.getName());
            boolean ok = t != null && f.renameTo(t);
            moved.add(new String[] {String.valueOf(s.id), s.path, ok ? t.getAbsolutePath() : ""});
            ids.add(s.id);
        }
        saveTrash(moved);
        removeFromQueue(ids);
        Library.get().hideForDelete(c, ids);

        Runnable commit = new Runnable() {
            @Override public void run() {
                if (pendingCommit != this) return;
                pendingCommit = null;
                hideUndo();
                commit(moved, ids);
            }
        };
        pendingCommit = commit;
        main.postDelayed(commit, UNDO_MS);
        showUndo(list.size() == 1 ? "Deleted" : list.size() + " songs deleted", () -> {
            if (pendingCommit != commit) return;
            main.removeCallbacks(commit);
            pendingCommit = null;
            for (String[] m : moved) {
                if (!m[2].isEmpty() && !new File(m[2]).renameTo(new File(m[1]))) Log.w(TAG, "undo: cannot move back " + m[1]);
            }
            saveTrash(new ArrayList<>());
            Library.get().unhide(c, ids);
        });
    }

    /** Removes the files and MediaStore rows for good, then cleans playlists and likes. */
    private void commit(List<String[]> moved, Set<Long> ids) {
        ContentResolver cr = c.getContentResolver();
        ArrayList<String> rescan = new ArrayList<>();
        for (String[] m : moved) {
            File f = new File(m[2].isEmpty() ? m[1] : m[2]);
            if (f.exists() && !f.delete()) Log.w(TAG, "cannot delete " + f);
            try {
                cr.delete(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, Long.parseLong(m[0])), null, null);
            } catch (RuntimeException e) {
                rescan.add(m[1]); // the file is gone; scanning its path drops the row
            }
        }
        if (!rescan.isEmpty()) MediaScannerConnection.scanFile(c, rescan.toArray(new String[0]), null, null);
        for (Playlist pl : store().all()) store().removeSongs(pl, ids);
        for (Long id : ids) stats().setLiked(id, false);
        saveTrash(new ArrayList<>());
        Library.get().unhide(c, ids);
    }

    private void removeFromQueue(Set<Long> ids) {
        Player p = player();
        List<Song> q = p.getQueue();
        boolean currentGone = false;
        for (int i = q.size() - 1; i >= 0; i--) {
            if (!ids.contains(q.get(i).id)) continue;
            if (i == p.getIndex()) { currentGone = true; continue; }
            p.removeQueueItem(i);
        }
        if (currentGone && p.getIndex() >= 0) p.removeQueueItem(p.getIndex());
    }

    /** The app's trash folder on the same storage as the file (phone or SD card), so the move is a cheap rename. */
    private File trashDirFor(String path) {
        for (File base : c.getExternalFilesDirs(null)) {
            if (base == null) continue;
            String b = base.getAbsolutePath();
            int cut = b.indexOf("/Android/data/");
            if (cut <= 0 || !path.startsWith(b.substring(0, cut) + "/")) continue;
            File t = new File(base, ".trash");
            return t.isDirectory() || t.mkdirs() ? t : null;
        }
        return null;
    }

    /** Remembers files waiting in the trash, so a crash before the 4 s are up still finishes the delete. */
    private void saveTrash(List<String[]> moved) {
        HashSet<String> set = new HashSet<>();
        for (String[] m : moved) set.add(m[0] + "\n" + m[1] + "\n" + m[2]);
        prefs().edit().putStringSet("trash", set).apply();
    }

    private void commitLeftovers() {
        if (leftoversChecked) return;
        leftoversChecked = true;
        Set<String> set = prefs().getStringSet("trash", null);
        if (set == null || set.isEmpty() || !Compat.allFiles(c)) return;
        ArrayList<String[]> moved = new ArrayList<>();
        HashSet<Long> ids = new HashSet<>();
        for (String e : set) {
            String[] m = e.split("\n", -1);
            if (m.length != 3) continue;
            try { ids.add(Long.parseLong(m[0])); moved.add(m); } catch (NumberFormatException ignored) { }
        }
        main.post(() -> commit(moved, ids));
    }

    private SharedPreferences prefs() { return c.getSharedPreferences("library_ui", Context.MODE_PRIVATE); }

    private void showUndo(String msg, Runnable undo) {
        hideUndo();
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dpi(20), 0, Ui.dpi(6), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(24));
        bg.setColor(0xFF2A2A2A);
        bar.setBackground(bg);
        TextView t = new TextView(c);
        t.setText(msg);
        t.setTextColor(Ui.TEXT_PRIMARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView u = new TextView(c);
        u.setText("Undo");
        u.setTextColor(Ui.TEXT_PRIMARY);
        u.setTypeface(Typeface.DEFAULT_BOLD);
        u.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        u.setGravity(Gravity.CENTER);
        u.setPadding(Ui.dpi(16), 0, Ui.dpi(16), 0);
        u.setOnClickListener(v -> { hideUndo(); undo.run(); });
        bar.addView(u, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(48)));
        View root = pages.getRootView();
        int width = root.getWidth() > 0 ? root.getWidth() - Ui.dpi(32) : ViewGroup.LayoutParams.MATCH_PARENT;
        PopupWindow w = new PopupWindow(bar, width, Ui.dpi(48), false);
        w.setBackgroundDrawable(new ColorDrawable(0));
        w.setAnimationStyle(android.R.style.Animation_Toast);
        try {
            w.showAtLocation(root, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, pages.undoOffset());
            undoBar = w;
        } catch (RuntimeException e) {
            toast(msg);
        }
    }

    private void hideUndo() {
        if (undoBar != null) {
            try { undoBar.dismiss(); } catch (RuntimeException ignored) { }
            undoBar = null;
        }
    }

    // ---------------- music folders ----------------

    /** Opens the system folder picker to add a music folder. */
    void pickMusicFolder() {
        Activity a = activity();
        if (a == null) return;
        try {
            a.startActivityForResult(MusicFolders.pickIntent(), MusicFolders.REQ_PICK);
        } catch (RuntimeException e) {
            toast("The folder picker is not available");
        }
    }

    void removeMusicFolder(String path) {
        boolean last = MusicFolders.get(c).size() == 1;
        LibSheet.confirm(c, "Remove “" + MusicFolders.label(path) + "”?",
                last ? "Its songs leave the library. With no music folder the library is empty until you choose one."
                     : "Its songs leave the library. The files stay on the phone.",
                "Remove", false, () -> MusicFolders.remove(c, path));
    }

    // ---------------- permission ----------------

    /** Asks for the music permission, or opens the app's settings if Android won't ask again. */
    void askPermission() {
        Activity a = activity();
        if (a == null) return;
        boolean asked = prefs().getBoolean("perm_asked", false);
        if (asked && !a.shouldShowRequestPermissionRationale(Library.permission())) {
            try {
                a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", c.getPackageName(), null)));
            } catch (RuntimeException ignored) { }
            toast("Allow “Music and audio” in Permissions");
            return;
        }
        prefs().edit().putBoolean("perm_asked", true).apply();
        a.requestPermissions(Library.permissions(), REQ_PERMS);
    }

    // ---------------- activity results ----------------

    /** The music-folder picker's answer. */
    static boolean onActivityResult(int req, int res, Intent data) {
        if (req != MusicFolders.REQ_PICK) return false;
        LibraryPages p = owner.get();
        if (p == null || res != Activity.RESULT_OK || data == null) return true;
        if (MusicFolders.handleResult(p.getContext(), data)) p.actions().toast("Music folder added");
        else p.actions().toast("Pick a folder on the phone storage or an SD card");
        return true;
    }

    // ---------------- helpers ----------------

    /** Songs from the phone's library only (shared songs from another phone are left out). */
    static List<Song> library(Collection<Song> songs) {
        ArrayList<Song> out = new ArrayList<>(songs.size());
        for (Song s : songs) if (s != null && !s.isExternal()) out.add(s);
        return out;
    }

    Activity activity() {
        Context x = c;
        while (x instanceof ContextWrapper) {
            if (x instanceof Activity) return (Activity) x;
            x = ((ContextWrapper) x).getBaseContext();
        }
        return null;
    }

    void toast(String msg) { Toast.makeText(c, msg, Toast.LENGTH_SHORT).show(); }
}
