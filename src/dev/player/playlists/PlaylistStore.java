package dev.player.playlists;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.player.library.Song;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.Text;

/**
 * The user's own playlists, kept as JSON in the app's files folder. Main thread only. Every change is saved in the
 * background at once and listeners are told.
 */
public final class PlaylistStore {
    private static final String TAG = "Playlists";
    private static PlaylistStore instance;

    private final AtomicFile file;
    private final ArrayList<Playlist> lists = new ArrayList<>();
    private final ArrayList<Runnable> listeners = new ArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "playlist-save");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private long nextId = 1;

    private PlaylistStore(Context c) {
        file = new AtomicFile(new File(c.getApplicationContext().getFilesDir(), "playlists.json"));
        load();
    }

    /** The shared store. */
    public static synchronized PlaylistStore get(Context c) {
        if (instance == null) instance = new PlaylistStore(c);
        return instance;
    }

    /** Runs r on the main thread after every change. */
    public void addListener(Runnable r) { if (!listeners.contains(r)) listeners.add(r); }

    public void removeListener(Runnable r) { listeners.remove(r); }

    /** All playlists by name. */
    public List<Playlist> all() {
        ArrayList<Playlist> out = new ArrayList<>(lists);
        out.sort((a, b) -> Text.compareKeys(Text.fold(a.name), Text.fold(b.name)));
        return out;
    }

    public List<Folder> sharedFolders() {
        Library lib = Library.get();
        ArrayList<Folder> folders = new ArrayList<>();
        for (Playlist p : all()) if (p.huddleFolder())
            folders.add(new Folder(p.id, p.name(), lib.songs(p.songIds())));
        folders.addAll(lib.sharedFolders());
        return folders;
    }

    public List<Playlist> sessions(long masterId) {
        ArrayList<Playlist> children = new ArrayList<>();
        Playlist master = get(masterId);
        if (master != null) for (Playlist p : lists) if (p.sessionOf(master)) children.add(p);
        return children;
    }

    /** The playlist with this id, or null. */
    public Playlist get(long id) {
        for (Playlist p : lists) if (p.id == id) return p;
        return null;
    }

    /** True if a playlist already has this name (any case). */
    public boolean exists(String name) {
        for (Playlist p : lists) if (p.name.equalsIgnoreCase(name.trim())) return true;
        return false;
    }

    /** name, or "name 2", "name 3"... so it does not clash with an existing playlist. */
    public String uniqueName(String name) {
        String base = name.trim().isEmpty() ? "Playlist" : name.trim();
        if (!exists(base)) return base;
        for (int i = 2; ; i++) if (!exists(base + " " + i)) return base + " " + i;
    }

    Playlist findHuddle(String group, String event) {
        for (Playlist p : lists) if (p.group.equals(group) && p.event.equals(event)) return p;
        return null;
    }

    Playlist huddle(String group, String event, String title) {
        Playlist p = findHuddle(group, event);
        if (p != null) return p;
        p = new Playlist(nextId++, uniqueName(title));
        p.group = group;
        p.event = event;
        p.created = p.modified = System.currentTimeMillis();
        lists.add(p);
        changed();
        return p;
    }

    /** Makes a new empty playlist (the name is made unique). */
    public Playlist create(String name) {
        Playlist p = new Playlist(nextId++, uniqueName(name));
        p.created = p.modified = System.currentTimeMillis();
        lists.add(p);
        changed();
        return p;
    }

    public void rename(Playlist p, String name) {
        String n = name.trim();
        if (n.isEmpty() || n.equals(p.name)) return;
        p.name = n.equalsIgnoreCase(p.name) ? n : uniqueName(n);
        touch(p);
    }

    public void delete(Playlist p) {
        if (lists.remove(p)) changed();
    }

    /** Appends songs that are not in the playlist yet; returns how many were added. */
    public int add(Playlist p, Collection<Song> songs) {
        int n = 0;
        java.util.HashSet<Long> have = new java.util.HashSet<>(p.songIds);
        for (Song s : songs) if (have.add(s.id)) { p.songIds.add(s.id); n++; }
        if (n > 0) touch(p);
        return n;
    }

    /** Replaces all songs (used by import and "save queue"). */
    public void setSongs(Playlist p, List<Song> songs) {
        p.songIds.clear();
        for (Song s : songs) p.songIds.add(s.id);
        touch(p);
    }

    /** Removes the song id at an index of songIds(). */
    public void removeAt(Playlist p, int index) {
        if (index < 0 || index >= p.songIds.size()) return;
        p.songIds.remove(index);
        touch(p);
    }

    /** Removes every entry of these song ids. */
    public void removeSongs(Playlist p, Collection<Long> ids) {
        if (p.songIds.removeAll(ids)) touch(p);
    }

    /** Moves an entry from one index to another. */
    public void move(Playlist p, int from, int to) {
        int n = p.songIds.size();
        if (from < 0 || from >= n || to < 0 || to >= n || from == to) return;
        p.songIds.add(to, p.songIds.remove(from));
        touch(p);
    }

    void touch(Playlist p) {
        p.modified = System.currentTimeMillis();
        changed();
    }

    private void changed() {
        save();
        for (Runnable r : new ArrayList<>(listeners)) main.post(r);
    }

    // ---------------- file ----------------

    private void load() {
        try {
            byte[] data = file.readFully();
            JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
            nextId = root.optLong("nextId", 1);
            JSONArray arr = root.optJSONArray("playlists");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Playlist p = new Playlist(o.getLong("id"), o.optString("name", "Playlist"));
                p.group = o.optString("group", "");
                p.event = o.optString("event", "");
                p.created = o.optLong("created");
                p.modified = o.optLong("modified");
                JSONArray ids = o.optJSONArray("songs");
                if (ids != null) for (int j = 0; j < ids.length(); j++) p.songIds.add(ids.getLong(j));
                lists.add(p);
                nextId = Math.max(nextId, p.id + 1);
            }
        } catch (java.io.FileNotFoundException e) {
            // first run: no playlists yet
        } catch (Exception e) {
            Log.w(TAG, "cannot read playlists", e);
        }
    }

    private void save() {
        String json;
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("nextId", nextId);
            JSONArray arr = new JSONArray();
            for (Playlist p : lists) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                if (!p.group.isEmpty()) o.put("group", p.group);
                if (!p.event.isEmpty()) o.put("event", p.event);
                o.put("created", p.created);
                o.put("modified", p.modified);
                JSONArray ids = new JSONArray();
                for (Long id : p.songIds) ids.put(id.longValue());
                o.put("songs", ids);
                arr.put(o);
            }
            root.put("playlists", arr);
            json = root.toString();
        } catch (Exception e) {
            Log.w(TAG, "cannot build playlist json", e);
            return;
        }
        io.execute(() -> {
            FileOutputStream out = null;
            try {
                out = file.startWrite();
                out.write(json.getBytes(StandardCharsets.UTF_8));
                file.finishWrite(out);
            } catch (Exception e) {
                Log.w(TAG, "cannot save playlists", e);
                if (out != null) file.failWrite(out);
            }
        });
    }

    /** "3 playlists" style count. */
    public static String count(int n) { return String.format(Locale.ROOT, "%d %s", n, n == 1 ? "playlist" : "playlists"); }
}
