package dev.player;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

import dev.player.library.Library;
import dev.player.library.MusicFolders;
import dev.player.library.Song;
import dev.player.library.Stats;
import dev.player.playback.Player;
import dev.player.playlists.M3u;
import dev.player.playlists.Playlist;
import dev.player.playlists.PlaylistStore;
import dev.player.ui.LibIcons;
import dev.player.ui.LibSheet;
import dev.player.ui.Ui;

/** What the library's menus do: queue edits, playlists, likes, song info, share, delete and M3U files. */
final class LibraryActions {
    private static final String TAG = "LibraryActions";
    static final int REQ_PERMS = 1, REQ_DELETE = 0x4C01, REQ_IMPORT = 0x4C02, REQ_EXPORT = 0x4C03;

    /** Waiting for the system's answer (kept static: the activity result can come after a rebuild). */
    private static List<Song> pendingDelete;
    private static long pendingExport = -1;
    private static WeakReference<LibraryPages> owner = new WeakReference<>(null);

    private final Context c;
    private final LibraryPages pages;
    private final Handler main = new Handler(Looper.getMainLooper());

    LibraryActions(LibraryPages pages) {
        this.pages = pages;
        this.c = pages.getContext();
        owner = new WeakReference<>(pages);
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
            s.item(dev.player.ui.Icons.PLAYLIST, p.name(), () -> {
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

    /** Opens the system's file picker to save the playlist as an M3U file. */
    void exportPlaylist(String name, long playlistId) {
        Activity a = activity();
        if (a == null) return;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/x-mpegurl");
        i.putExtra(Intent.EXTRA_TITLE, name.replaceAll("[\\\\/:*?\"<>|]", "_") + ".m3u");
        pendingExport = playlistId;
        try {
            a.startActivityForResult(i, REQ_EXPORT);
        } catch (RuntimeException e) {
            toast("No app can save files here");
        }
    }

    /** Opens the system's file picker to read an M3U file. */
    void importM3u() {
        Activity a = activity();
        if (a == null) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/x-mpegurl", "audio/mpegurl", "application/x-mpegurl",
                "application/vnd.apple.mpegurl", "audio/m3u", "text/plain", "application/octet-stream"});
        try {
            a.startActivityForResult(i, REQ_IMPORT);
        } catch (RuntimeException e) {
            toast("No app can open files here");
        }
    }

    // ---------------- likes ----------------

    void toggleLike(Song s) {
        if (s.isExternal()) return;
        boolean now = !stats().isLiked(s.id);
        stats().setLiked(s.id, now);
        toast(now ? "Added to Liked songs" : "Removed from Liked songs");
    }

    void like(List<Song> songs) {
        int n = 0;
        for (Song s : library(songs)) if (!stats().isLiked(s.id)) { stats().setLiked(s.id, true); n++; }
        toast(n == 0 ? "Already liked" : n == 1 ? "Added to Liked songs" : n + " songs added to Liked songs");
    }

    // ---------------- song info ----------------

    void showInfo(Song s) {
        LibSheet sheet = new LibSheet(c);
        sheet.title(s.title);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dpi(24), Ui.dpi(4), Ui.dpi(24), Ui.dpi(12));
        pair(box, "Artist", s.artist);
        pair(box, "Album", s.album);
        if (!s.albumArtist.equals(s.artist)) pair(box, "Album artist", s.albumArtist);
        if (!s.genre.isEmpty()) pair(box, "Genre", s.genre);
        if (s.year > 0) pair(box, "Year", String.valueOf(s.year));
        if (s.track > 0) pair(box, "Track", (s.disc > 0 ? s.disc + "-" : "") + s.track);
        pair(box, "Length", LibraryPages.formatTime(s.duration));
        String fmt = s.format();
        if (s.bitrate > 0) fmt += (fmt.isEmpty() ? "" : " · ") + Math.round(s.bitrate / 1000f) + " kbps";
        if (!fmt.isEmpty()) pair(box, "Format", fmt);
        if (s.size > 0) pair(box, "Size", Formatter.formatShortFileSize(c, s.size));
        if (s.dateAdded > 0) pair(box, "Added", DateUtils.formatDateTime(c, s.dateAdded * 1000,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR));
        if (!s.isExternal()) {
            int plays = stats().count(s.id);
            long last = stats().lastPlayed(s.id);
            pair(box, "Plays", plays == 0 ? "Not played yet" : plays + (plays == 1 ? " time" : " times")
                    + (last > 0 ? ", last " + DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS).toString().toLowerCase(Locale.ROOT) : ""));
        }
        pair(box, "File", s.path);
        sheet.custom(box);
        sheet.show();
    }

    private void pair(LinearLayout box, String k, String v) {
        LinearLayout r = new LinearLayout(c);
        r.setPadding(0, Ui.dpi(7), 0, Ui.dpi(7));
        TextView kt = new TextView(c);
        kt.setText(k);
        kt.setTextColor(Ui.TEXT_META);
        kt.setTextSize(13);
        r.addView(kt, new LinearLayout.LayoutParams(Ui.dpi(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView vt = new TextView(c);
        vt.setText(v);
        vt.setTextColor(Ui.TEXT_PRIMARY);
        vt.setTextSize(14);
        vt.setTextIsSelectable(true);
        vt.setGravity(Gravity.START);
        r.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(r);
    }

    // ---------------- share ----------------

    void share(List<Song> songs) {
        List<Song> list = library(songs);
        if (list.isEmpty()) { toast("This song can't be shared"); return; }
        Intent i;
        if (list.size() == 1) {
            Song s = list.get(0);
            i = new Intent(Intent.ACTION_SEND);
            i.setType(s.mime.isEmpty() ? "audio/*" : s.mime);
            i.putExtra(Intent.EXTRA_STREAM, s.uri());
            i.putExtra(Intent.EXTRA_TITLE, s.title);
        } else {
            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.setType("audio/*");
            ArrayList<Uri> uris = new ArrayList<>();
            for (Song s : list) uris.add(s.uri());
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            c.startActivity(Intent.createChooser(i, list.size() == 1 ? "Share song" : "Share " + list.size() + " songs"));
        } catch (RuntimeException e) {
            toast("No app to share with");
        }
    }

    // ---------------- delete ----------------

    /** Confirms, then asks the system to delete the files (Android shows its own prompt too). */
    void delete(List<Song> songs) {
        List<Song> list = library(songs);
        if (list.isEmpty()) { toast("This song can't be deleted here"); return; }
        String title = list.size() == 1 ? "Delete this song?" : "Delete " + list.size() + " songs?";
        String msg = list.size() == 1
                ? "“" + list.get(0).title + "” will be removed from this phone. This can't be undone."
                : "These files will be removed from this phone. This can't be undone.";
        LibSheet.confirm(c, title, msg, "Delete", true, () -> requestDelete(list));
    }

    private void requestDelete(List<Song> list) {
        Activity a = activity();
        if (a == null) return;
        ArrayList<Uri> uris = new ArrayList<>();
        for (Song s : list) uris.add(s.uri());
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(c.getContentResolver(), uris);
            pendingDelete = new ArrayList<>(list);
            a.startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
        } catch (Exception e) {
            Log.w(TAG, "delete request failed", e);
            pendingDelete = null;
            toast("Can't delete these files");
        }
    }

    /** After a delete: take the songs out of the queue and playlists, then rescan. */
    private void afterDelete(List<Song> gone) {
        HashSet<Long> ids = new HashSet<>();
        for (Song s : gone) ids.add(s.id);
        // the files may still be listed if the user said no; only clean up what is really gone
        Set<Long> still = existing(ids);
        ids.removeAll(still);
        if (ids.isEmpty()) { toast("Nothing was deleted"); return; }
        Player p = player();
        List<Song> q = p.getQueue();
        boolean currentGone = false;
        for (int i = q.size() - 1; i >= 0; i--) {
            if (!ids.contains(q.get(i).id)) continue;
            if (i == p.getIndex()) { currentGone = true; continue; }
            p.removeQueueItem(i);
        }
        if (currentGone && p.getIndex() >= 0) p.removeQueueItem(p.getIndex());
        for (Playlist pl : store().all()) store().removeSongs(pl, ids);
        for (Long id : ids) stats().setLiked(id, false);
        toast(ids.size() == 1 ? "Song deleted" : ids.size() + " songs deleted");
        Library.get().reload(c, null);
    }

    private Set<Long> existing(Set<Long> ids) {
        HashSet<Long> out = new HashSet<>();
        StringBuilder sel = new StringBuilder(MediaStore.Audio.Media._ID + " IN (");
        int n = 0;
        for (Long id : ids) { sel.append(n++ == 0 ? "" : ",").append(id); }
        sel.append(')');
        try (Cursor q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[] {MediaStore.Audio.Media._ID}, sel.toString(), null, null)) {
            if (q != null) while (q.moveToNext()) out.add(q.getLong(0));
        } catch (RuntimeException e) {
            Log.w(TAG, "check after delete failed", e);
        }
        return out;
    }

    // ---------------- folders ----------------

    void excludeFolder(String path, String name) {
        LibSheet.confirm(c, "Hide “" + name + "”?",
                "Songs in this folder and its sub-folders leave the library. You can bring them back in Library settings.",
                "Hide folder", false, () -> {
                    Set<String> set = new LinkedHashSet<>(Prefs.get(c).getStringSet(Prefs.EXCLUDED_FOLDERS, new HashSet<>()));
                    set.add(path);
                    Prefs.get(c).edit().putStringSet(Prefs.EXCLUDED_FOLDERS, set).apply();
                    Library.get().reload(c, () -> toast("Folder hidden"));
                });
    }

    void includeFolder(String path) {
        Set<String> set = new LinkedHashSet<>(Prefs.get(c).getStringSet(Prefs.EXCLUDED_FOLDERS, new HashSet<>()));
        if (set.remove(path)) {
            Prefs.get(c).edit().putStringSet(Prefs.EXCLUDED_FOLDERS, set).apply();
            Library.get().reload(c, () -> toast("Folder is back in the library"));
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
        LibSheet.confirm(c, "Remove \u201C" + MusicFolders.label(path) + "\u201D?",
                last ? "Its songs leave the library. With no music folder the library is empty until you choose one."
                     : "Its songs leave the library. The files stay on the phone.",
                "Remove", false, () -> MusicFolders.remove(c, path));
    }

    // ---------------- permission ----------------

    /** Asks for the music permission, or opens the app's settings if Android won't ask again. */
    void askPermission() {
        Activity a = activity();
        if (a == null) return;
        boolean asked = Prefs.get(c).getBoolean("lib_perm_asked", false);
        if (asked && !a.shouldShowRequestPermissionRationale(Library.permission())) {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", c.getPackageName(), null));
            try { a.startActivity(i); } catch (RuntimeException ignored) { }
            toast("Allow “Music and audio” in Permissions");
            return;
        }
        Prefs.get(c).edit().putBoolean("lib_perm_asked", true).apply();
        a.requestPermissions(new String[] {Library.permission()}, REQ_PERMS);
    }

    // ---------------- activity results ----------------

    static boolean onActivityResult(int req, int res, Intent data) {
        if (req != REQ_DELETE && req != REQ_IMPORT && req != REQ_EXPORT && req != MusicFolders.REQ_PICK) return false;
        LibraryPages p = owner.get();
        if (req == MusicFolders.REQ_PICK) {
            if (res != Activity.RESULT_OK || data == null) return true;
            Context ctx = p != null ? p.getContext() : null;
            if (ctx == null) return true;
            if (MusicFolders.handleResult(ctx, data)) p.actions().toast("Music folder added");
            else p.actions().toast("Pick a folder on the phone storage or an SD card");
            return true;
        }
        if (p == null) return true;
        LibraryActions a = p.actions();
        if (req == REQ_DELETE) {
            List<Song> list = pendingDelete;
            pendingDelete = null;
            if (list == null) return true;
            if (res == Activity.RESULT_OK) a.afterDelete(list); else a.toast("Nothing was deleted");
        } else if (req == REQ_EXPORT) {
            long id = pendingExport;
            pendingExport = -1;
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) a.writeExport(id, data.getData());
        } else if (res == Activity.RESULT_OK && data != null && data.getData() != null) {
            a.readImport(data.getData());
        }
        return true;
    }

    private void writeExport(long id, Uri uri) {
        List<Song> songs = pages.songsOfPlaylistId(id);
        if (songs == null) { toast("Playlist not found"); return; }
        String text = M3u.write(songs);
        ContentResolver cr = c.getContentResolver();
        new Thread(() -> {
            boolean ok;
            try (OutputStream out = cr.openOutputStream(uri, "wt")) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                ok = true;
            } catch (Exception e) {
                Log.w(TAG, "export failed", e);
                ok = false;
            }
            boolean done = ok;
            main.post(() -> toast(done ? "Saved " + songs.size() + (songs.size() == 1 ? " song" : " songs") : "Could not save the file"));
        }, "m3u-export").start();
    }

    private void readImport(Uri uri) {
        ContentResolver cr = c.getContentResolver();
        new Thread(() -> {
            String text = null, name = "Imported playlist";
            try (Cursor q = cr.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (q != null && q.moveToFirst() && q.getString(0) != null) {
                    name = q.getString(0);
                    int dot = name.lastIndexOf('.');
                    if (dot > 0) name = name.substring(0, dot);
                }
            } catch (RuntimeException ignored) { }
            try (InputStream in = cr.openInputStream(uri)) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n, total = 0;
                while ((n = in.read(b)) > 0 && total < 4 << 20) { buf.write(b, 0, n); total += n; }
                text = buf.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "import failed", e);
            }
            String t = text, nm = name;
            main.post(() -> finishImport(t, nm));
        }, "m3u-import").start();
    }

    private void finishImport(String text, String name) {
        if (text == null) { toast("Could not read the file"); return; }
        M3u.Parsed parsed = M3u.parse(text, Library.get());
        if (parsed.songs.isEmpty()) {
            toast(parsed.missing > 0 ? "None of its " + parsed.missing + " songs are on this phone" : "No songs in this file");
            return;
        }
        Playlist p = store().create(name);
        store().setSongs(p, parsed.songs);
        toast("Imported " + parsed.songs.size() + (parsed.songs.size() == 1 ? " song" : " songs")
                + (parsed.missing > 0 ? ", " + parsed.missing + " not found" : ""));
        pages.openPlaylist(p);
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
