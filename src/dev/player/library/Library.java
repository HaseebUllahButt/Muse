package dev.player.library;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The music library read from MediaStore. Loads on a background thread; all getters and
 * callbacks are for the main thread. Lists are read-only and replaced as a whole on reload.
 */
public final class Library {
    private static final String TAG = "Library";
    private static final Library INSTANCE = new Library();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Runnable> listeners = new ArrayList<>();
    private final ArrayList<Runnable> waiting = new ArrayList<>();
    private boolean loaded, loading;

    private List<Song> songs = Collections.emptyList();
    private List<Album> albums = Collections.emptyList();
    private List<Artist> artists = Collections.emptyList();
    private List<Folder> folders = Collections.emptyList();
    private Map<Long, Song> byId = Collections.emptyMap();
    private Map<Long, Album> albumById = Collections.emptyMap();
    private Map<String, Folder> folderByPath = Collections.emptyMap();

    private Library() {}

    /** The single library instance. */
    public static Library get() { return INSTANCE; }

    /** The storage permission needed on this Android version. */
    public static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** True if the app may read music files. */
    public static boolean hasPermission(Context c) {
        return c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    /** Loads once; runs done (may be null) on the main thread when ready. */
    public void load(Context c, Runnable done) {
        if (loaded && !loading) { if (done != null) main.post(done); return; }
        start(c, done);
    }

    /** Rescans MediaStore even if already loaded. */
    public void reload(Context c, Runnable done) { start(c, done); }

    /** True once the first scan has finished. */
    public boolean isLoaded() { return loaded; }

    /** Adds a callback run on the main thread after every (re)load. */
    public void addListener(Runnable r) { if (!listeners.contains(r)) listeners.add(r); }

    /** Removes a callback added with addListener. */
    public void removeListener(Runnable r) { listeners.remove(r); }

    /** All songs, by title. */
    public List<Song> songs() { return songs; }

    /** All albums, by title. Songs inside are in track order. */
    public List<Album> albums() { return albums; }

    /** All artists, by name. */
    public List<Artist> artists() { return artists; }

    /** All folders that hold music, by name. Songs inside are in file name order. */
    public List<Folder> folders() { return folders; }

    /** The song with this MediaStore id, or null. */
    public Song song(long id) { return byId.get(id); }

    /** The album a song belongs to, or null. */
    public Album albumOf(Song s) { return s == null ? null : albumById.get(s.albumId); }

    /** The folder a song is in, or null. */
    public Folder folderOf(Song s) { return s == null ? null : folderByPath.get(s.folder); }

    private void start(Context c, Runnable done) {
        if (done != null) waiting.add(done);
        if (loading) return;
        loading = true;
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            Scan scan = scan(app);
            main.post(() -> publish(scan));
        }, "library-scan");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private void publish(Scan s) {
        songs = s.songs; albums = s.albums; artists = s.artists; folders = s.folders;
        byId = s.byId; albumById = s.albumById; folderByPath = s.folderByPath;
        loaded = true;
        loading = false;
        ArrayList<Runnable> run = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable r : new ArrayList<>(listeners)) r.run();
        for (Runnable r : run) r.run();
    }

    private static final class Scan {
        List<Song> songs; List<Album> albums; List<Artist> artists; List<Folder> folders;
        Map<Long, Song> byId; Map<Long, Album> albumById; Map<String, Folder> folderByPath;
    }

    private static Scan scan(Context c) {
        long t0 = SystemClock.uptimeMillis();
        ArrayList<Song> all = new ArrayList<>();
        if (hasPermission(c)) {
            String[] cols = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ARTIST, MediaStore.Audio.Media.GENRE,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.ARTIST_ID,
            };
            try (Cursor q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                    MediaStore.Audio.Media.IS_MUSIC + " != 0", null, null)) {
                if (q != null) {
                    all.ensureCapacity(q.getCount());
                    while (q.moveToNext()) {
                        all.add(new Song(q.getLong(0), q.getString(1), q.getString(2), q.getString(3),
                                q.getString(4), q.getString(5), q.getInt(6), q.getInt(7), q.getInt(8),
                                q.getLong(9), q.getString(10), q.getLong(11), q.getLong(12)));
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "MediaStore query failed", e);
            }
        }

        Scan s = new Scan();
        HashMap<Long, Song> byId = new HashMap<>();
        LinkedHashMap<Long, ArrayList<Song>> albumSongs = new LinkedHashMap<>();
        LinkedHashMap<String, ArrayList<Song>> folderSongs = new LinkedHashMap<>();
        for (Song song : all) {
            byId.put(song.id, song);
            albumSongs.computeIfAbsent(song.albumId, k -> new ArrayList<>()).add(song);
            folderSongs.computeIfAbsent(song.folder, k -> new ArrayList<>()).add(song);
        }

        ArrayList<Album> albums = new ArrayList<>();
        HashMap<Long, Album> albumById = new HashMap<>();
        for (Map.Entry<Long, ArrayList<Song>> e : albumSongs.entrySet()) {
            ArrayList<Song> list = e.getValue();
            list.sort(Sort.TRACK);
            Album a = new Album(e.getKey(), Collections.unmodifiableList(list));
            albums.add(a);
            albumById.put(a.id, a);
        }
        albums.sort(Sort.ALBUM_TITLE);

        ArrayList<Folder> folders = new ArrayList<>();
        HashMap<String, Folder> folderByPath = new HashMap<>();
        for (Map.Entry<String, ArrayList<Song>> e : folderSongs.entrySet()) {
            ArrayList<Song> list = e.getValue();
            list.sort(Sort.PATH);
            Folder f = new Folder(e.getKey(), Collections.unmodifiableList(list));
            folders.add(f);
            folderByPath.put(f.path, f);
        }
        folders.sort(Sort.FOLDER_NAME);

        // Artists by lower-case name; albums go under their album artist.
        LinkedHashMap<String, ArrayList<Song>> artistSongs = new LinkedHashMap<>();
        HashMap<String, String> artistName = new HashMap<>();
        for (Song song : all) {
            String key = song.artist.toLowerCase();
            artistName.putIfAbsent(key, song.artist);
            artistSongs.computeIfAbsent(key, k -> new ArrayList<>()).add(song);
        }
        HashMap<String, ArrayList<Album>> artistAlbums = new HashMap<>();
        for (Album a : albums) artistAlbums.computeIfAbsent(a.artist.toLowerCase(), k -> new ArrayList<>()).add(a);
        ArrayList<Artist> artists = new ArrayList<>();
        for (Map.Entry<String, ArrayList<Song>> e : artistSongs.entrySet()) {
            ArrayList<Song> list = e.getValue();
            list.sort(Sort.ALBUM);
            ArrayList<Album> al = artistAlbums.getOrDefault(e.getKey(), new ArrayList<>());
            artists.add(new Artist(artistName.get(e.getKey()), Collections.unmodifiableList(al),
                    Collections.unmodifiableList(list)));
        }
        artists.sort(Sort.ARTIST_NAME);

        all.sort(Sort.TITLE);
        s.songs = Collections.unmodifiableList(all);
        s.albums = Collections.unmodifiableList(albums);
        s.artists = Collections.unmodifiableList(artists);
        s.folders = Collections.unmodifiableList(folders);
        s.byId = byId;
        s.albumById = albumById;
        s.folderByPath = folderByPath;
        Log.i(TAG, "scanned " + all.size() + " songs, " + albums.size() + " albums, " + artists.size()
                + " artists, " + folders.size() + " folders in " + (SystemClock.uptimeMillis() - t0) + " ms");
        return s;
    }
}
