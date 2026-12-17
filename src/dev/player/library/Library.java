package dev.player.library;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import dev.player.Prefs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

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
    private boolean loaded, loading, reloadAgain, scanningFolders;
    private int version, hidden;
    /** Songs being deleted (Undo still possible): left out of every scan. */
    private static final Set<Long> pendingDelete = java.util.Collections.synchronizedSet(new HashSet<>());
    private boolean scannedWithPermission;
    /** Callbacks of the scan now running, and whether it could read music. Main thread only. */
    private ArrayList<Runnable> running;
    private boolean runningPermitted;
    private Context app;
    private ContentObserver observer;
    private final Runnable rescan = () -> { if (loaded && app != null && hasPermission(app)) start(app, null); };

    private List<Song> songs = Collections.emptyList();
    private List<Album> albums = Collections.emptyList();
    private List<Artist> artists = Collections.emptyList();
    private List<Folder> folders = Collections.emptyList();
    private List<Folder> sharedFolders = Collections.emptyList();
    private Map<Long, Song> byId = Collections.emptyMap();
    private Map<Long, Album> albumById = Collections.emptyMap();
    private Map<String, Folder> folderByPath = Collections.emptyMap();
    private List<Group> genres = Collections.emptyList(), years = Collections.emptyList(),
            albumArtists = Collections.emptyList();
    private Map<String, Artist> artistByKey = Collections.emptyMap();
    private Map<String, FolderNode> nodeByPath = Collections.emptyMap();
    private FolderNode folderRoot;

    private Library() {}

    /** The single library instance. */
    public static Library get() { return INSTANCE; }

    /** The storage permission needed on this Android version. */
    public static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** Permissions to ask for with music access. Android 10 also needs write access to delete songs. */
    public static String[] permissions() {
        return Build.VERSION.SDK_INT >= 30 ? new String[] {permission()}
                : new String[] {permission(), Manifest.permission.WRITE_EXTERNAL_STORAGE};
    }

    /** True if the app may read music files. */
    public static boolean hasPermission(Context c) {
        return c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    /** Loads once; runs done (may be null) on the main thread when ready. */
    public void load(Context c, Runnable done) {
        boolean permitted = hasPermission(c);
        // A scan already running gives the same result, so wait for it instead of starting a second one.
        if (loading && (runningPermitted || !permitted)) { if (done != null) running.add(done); return; }
        if (loaded && !loading && (scannedWithPermission || !permitted)) { if (done != null) main.post(done); return; }
        start(c, done);
    }

    /** Rescans MediaStore even if already loaded. */
    public void reload(Context c, Runnable done) { start(c, done); }

    /** Ask Android to index the chosen trees before reading MediaStore again. */
    public void rescanFolders(Context c, Consumer<Boolean> done) {
        if (scanningFolders) return;
        Context context = c.getApplicationContext();
        Set<String> folders = MusicFolders.get(context);
        if (folders.isEmpty() || !hasPermission(context)) { done.accept(false); return; }
        scanningFolders = true;
        main.removeCallbacks(rescan);
        class FolderScan implements MediaScannerConnection.OnScanCompletedListener {
            int remaining = folders.size();
            boolean success = true;
            final Runnable timeout = () -> finish(false);

            @Override public void onScanCompleted(String path, Uri uri) {
                main.post(() -> {
                    if (remaining == 0) return;
                    if (uri == null) success = false;
                    if (--remaining == 0) finish(success);
                });
            }

            void finish(boolean ok) {
                remaining = 0;
                main.removeCallbacks(timeout);
                reload(context, () -> {
                    scanningFolders = false;
                    done.accept(ok && scannedWithPermission);
                });
            }
        }
        FolderScan scan = new FolderScan();
        main.postDelayed(scan.timeout, 120_000);
        try {
            MediaScannerConnection.scanFile(context, folders.toArray(new String[0]), null, scan);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot scan music folders", e);
            scan.finish(false);
        }
    }

    /** True once the first scan has finished. */
    public boolean isLoaded() { return loaded; }

    /** True while a scan runs. */
    public boolean isLoading() { return loading; }

    /** Goes up by one after every finished scan, so views can tell if their data is stale. */
    public int version() { return version; }

    /** Songs left out in the last scan: short songs, excluded folders, voice notes and call recordings. */
    public int hiddenCount() { return hidden; }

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

    /** All folders that hold music, by name. */
    public List<Folder> folders() { return folders; }

    /** Songs saved by this player, grouped by sender. Other files in those folders stay private. */
    public List<Folder> sharedFolders() { return sharedFolders; }

    /** The song with this MediaStore id, or null. */
    public Song song(long id) { return byId.get(id); }

    /** The album a song belongs to, or null. */
    public Album albumOf(Song s) { return s == null ? null : albumById.get(s.albumId); }

    /** The folder a song is in, or null. */
    public Folder folderOf(Song s) { return s == null ? null : folderByPath.get(s.folder); }

    /** Genres by name; songs without a genre are in "Unknown genre" at the end. */
    public List<Group> genres() { return genres; }

    /** Years, newest first; "Unknown year" last. */
    public List<Group> years() { return years; }

    /** Album artists by name, each with its albums. */
    public List<Group> albumArtists() { return albumArtists; }

    /** The album with this id, or null. */
    public Album album(long id) { return albumById.get(id); }

    /** The artist with this name (any case), or null. */
    public Artist artist(String name) { return name == null ? null : artistByKey.get(name.toLowerCase(Locale.ROOT)); }

    /** The group of this kind and name, or null. */
    public Group group(int kind, String name) {
        List<Group> list = kind == Group.GENRE ? genres : kind == Group.YEAR ? years : albumArtists;
        for (Group g : list) if (g.name.equals(name)) return g;
        return null;
    }

    /** Top of the folder tree: the deepest folder that holds every music folder. Null before the first scan. */
    public FolderNode folderRoot() { return folderRoot; }

    /** The folder tree node for a path, or null. */
    public FolderNode folderNode(String path) { return nodeByPath.get(path); }

    /** Hides songs at once (a delete waiting for Undo) and rescans; the files are not touched here. */
    public void hideForDelete(Context c, Set<Long> ids) {
        pendingDelete.addAll(ids);
        reload(c, null);
    }

    /** Brings hidden songs back (Undo) or forgets them after the real delete; rescans. */
    public void unhide(Context c, Set<Long> ids) {
        pendingDelete.removeAll(ids);
        reload(c, null);
    }

    /** Songs for these ids, in the same order, skipping ids that are gone. */
    public List<Song> songs(List<Long> ids) {
        ArrayList<Song> out = new ArrayList<>(ids.size());
        for (Long id : ids) { Song s = byId.get(id); if (s != null) out.add(s); }
        return out;
    }

    private void start(Context c, Runnable done) {
        if (done != null) waiting.add(done);
        Context appCtx = c.getApplicationContext();
        app = appCtx;
        watch(appCtx);
        if (loading) { reloadAgain = true; return; }
        loading = true;
        // A reload requested during this query needs the results of the next query.
        ArrayList<Runnable> callbacks = new ArrayList<>(waiting);
        waiting.clear();
        running = callbacks;
        runningPermitted = hasPermission(appCtx);
        Thread t = new Thread(() -> {
            Scan scan = scan(appCtx);
            main.post(() -> publish(scan, callbacks));
        }, "library-scan");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /** Rescans a moment after MediaStore reports a change (songs added, removed or edited). */
    private void watch(Context c) {
        if (observer != null) return;
        observer = new ContentObserver(main) {
            @Override public void onChange(boolean self, Uri uri) {
                if (scanningFolders) return;
                main.removeCallbacks(rescan);
                main.postDelayed(rescan, 2000);
            }
        };
        try {
            c.getContentResolver().registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot watch MediaStore", e);
        }
    }

    private void publish(Scan s, List<Runnable> callbacks) {
        songs = s.songs; albums = s.albums; artists = s.artists; folders = s.folders;
        sharedFolders = s.sharedFolders;
        byId = s.byId; albumById = s.albumById; folderByPath = s.folderByPath;
        genres = s.genres; years = s.years; albumArtists = s.albumArtists; artistByKey = s.artistByKey;
        nodeByPath = s.nodeByPath; folderRoot = s.folderRoot; hidden = s.hidden;
        scannedWithPermission = s.permitted;
        loaded = true;
        loading = false;
        running = null; // The local list below owns the callbacks until delivery.
        version++;
        for (Runnable r : new ArrayList<>(listeners)) r.run();
        for (Runnable r : callbacks) r.run();
        if (reloadAgain && app != null) { reloadAgain = false; start(app, null); }
    }

    private static final class Scan {
        List<Song> songs; List<Album> albums; List<Artist> artists; List<Folder> folders;
        Map<Long, Song> byId; Map<Long, Album> albumById; Map<String, Folder> folderByPath;
        List<Folder> sharedFolders;
        List<Group> genres, years, albumArtists;
        Map<String, Artist> artistByKey;
        Map<String, FolderNode> nodeByPath;
        FolderNode folderRoot;
        int hidden;
        boolean permitted;
    }

    /** True if the song should be left out by the library settings. */
    private static boolean hiddenBy(Song s, int minMs, Set<String> excluded) {
        if (s.duration > 0 && s.duration < minMs) return true;
        for (String ex : excluded) {
            if (ex == null || ex.isEmpty()) continue;
            if (s.folder.equals(ex) || s.folder.startsWith(ex.endsWith("/") ? ex : ex + "/")) return true;
        }
        return false;
    }

    private static final Comparator<Album> ALBUM_BY_YEAR = (a, b) -> {
        int c = Integer.compare(a.year, b.year);
        return c != 0 ? c : Text.compareKeys(a.key, b.key);
    };

    /** Android 10 has no album artist, genre, bit rate or change count in its song list. Those columns hold the ID. */
    private static final boolean NEW = Build.VERSION.SDK_INT >= 30;

    private static Song readSong(Cursor q, String path) {
        return new Song(q.getLong(0), q.getString(1), q.getString(2), q.getString(3),
                NEW ? q.getString(4) : null, NEW ? q.getString(5) : null, q.getInt(6), q.getInt(7), q.getInt(8),
                q.getLong(9), path, q.getLong(11), q.getLong(12),
                q.getLong(13), NEW ? q.getInt(14) : 0, q.getString(15), q.getLong(17), NEW ? q.getLong(18) : 0);
    }

    private static Scan scan(Context c) {
        long t0 = SystemClock.uptimeMillis();
        ArrayList<Song> all = new ArrayList<>();
        HashMap<String, List<Song>> received = new HashMap<>();
        int minMs = Prefs.integer(c, Prefs.MIN_SONG_MS, 30000);
        Set<String> excluded = new HashSet<>(Prefs.get(c).getStringSet(Prefs.EXCLUDED_FOLDERS, Collections.emptySet()));
        Set<String> chosen = new HashSet<>(Prefs.get(c).getStringSet(Prefs.MUSIC_FOLDERS, Collections.emptySet()));
        int hidden = 0;
        if (hasPermission(c)) {
            long renameSince = SongRename.since(c);
            Set<Long> queued = renameSince == Long.MAX_VALUE ? Collections.emptySet() : SongRename.queued(c);
            String[] cols = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, NEW ? MediaStore.Audio.Media.ALBUM_ARTIST : MediaStore.Audio.Media._ID,
                NEW ? MediaStore.Audio.Media.GENRE : MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.ARTIST_ID,
                MediaStore.Audio.Media.SIZE, NEW ? MediaStore.Audio.Media.BITRATE : MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.MIME_TYPE,
                Build.VERSION.SDK_INT >= 29 ? MediaStore.Audio.Media.OWNER_PACKAGE_NAME : MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATE_MODIFIED,
                NEW ? MediaStore.Audio.Media.GENERATION_MODIFIED : MediaStore.Audio.Media._ID,
                Build.VERSION.SDK_INT >= 29 ? MediaStore.Audio.Media.VOLUME_NAME : MediaStore.Audio.Media._ID,
            };
            try (Cursor q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                    MediaStore.Audio.Media.IS_MUSIC + " != 0", null, null)) {
                if (q != null) {
                    all.ensureCapacity(q.getCount());
                    while (q.moveToNext()) {
                        String path = q.getString(10);
                        if (!MusicFolders.insideAny(path, chosen)) continue;
                        if (MusicFolders.isJunk(path)) { hidden++; continue; }
                        Song s = readSong(q, path);
                        if (pendingDelete.contains(s.id)) continue;
                        if (hiddenBy(s, minMs, excluded)) { hidden++; continue; }
                        if (NEW && s.dateAdded >= renameSince && !c.getPackageName().equals(q.getString(16))
                                && SongRename.allowed(s, q.getString(1), q.getString(2), queued)) {
                            String renamed = SongRename.apply(c, s, q.getString(19));
                            if (!path.equals(renamed)) s = readSong(q, renamed);
                        }
                        all.add(s);
                        if ((Build.VERSION.SDK_INT < 29 || c.getPackageName().equals(q.getString(16))) && MusicFolders.receivedFolder(c, s.folder))
                            received.computeIfAbsent(s.folder, k -> new ArrayList<>()).add(s);
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "MediaStore query failed", e);
            }
        }

        Scan s = new Scan();
        s.hidden = hidden;
        s.permitted = hasPermission(c);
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
            Folder f = new Folder(e.getKey(), e.getValue(), received.containsKey(e.getKey()), null);
            folders.add(f);
            folderByPath.put(f.path, f);
        }
        folders.sort(Sort.FOLDER_NAME);
        ArrayList<Folder> shared = new ArrayList<>();
        HashMap<String, String> senders = new HashMap<>();
        for (Folder f : folders) {
            if (!received.containsKey(f.path)) continue;
            senders.put(f.path, MusicFolders.sender(c, f.name));
            shared.add(f);
        }
        // Stable sort keeps the other senders in folder name order.
        shared.sort(Comparator.comparingInt(f -> SharedSender.rank(f.name, senders.get(f.path))));
        Set<String> labels = new HashSet<>();
        shared.replaceAll(f -> {
            List<Song> tracks = received.get(f.path);
            String label = SharedSender.label(f.name, senders.get(f.path), labels);
            return new Folder(f.path, tracks, true, label);
        });
        s.sharedFolders = Collections.unmodifiableList(shared);

        // Artists by lower-case name; an artist's albums are those with any of their songs or credited to them.
        LinkedHashMap<String, ArrayList<Song>> artistSongs = new LinkedHashMap<>();
        HashMap<String, String> artistName = new HashMap<>();
        HashMap<String, LinkedHashSet<Album>> artistAlbums = new HashMap<>();
        for (Song song : all) {
            String key = song.artist.toLowerCase(Locale.ROOT);
            artistName.putIfAbsent(key, song.artist);
            artistSongs.computeIfAbsent(key, k -> new ArrayList<>()).add(song);
            Album a = albumById.get(song.albumId);
            if (a != null) artistAlbums.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(a);
        }
        ArrayList<Artist> artists = new ArrayList<>();
        HashMap<String, Artist> artistByKey = new HashMap<>();
        for (Map.Entry<String, ArrayList<Song>> e : artistSongs.entrySet()) {
            ArrayList<Song> list = e.getValue();
            list.sort(Sort.ALBUM);
            LinkedHashSet<Album> set = artistAlbums.get(e.getKey());
            ArrayList<Album> al = set == null ? new ArrayList<>() : new ArrayList<>(set);
            al.sort(ALBUM_BY_YEAR);
            Artist ar = new Artist(artistName.get(e.getKey()), Collections.unmodifiableList(al),
                    Collections.unmodifiableList(list));
            artists.add(ar);
            artistByKey.put(e.getKey(), ar);
        }
        artists.sort(Sort.ARTIST_NAME);

        all.sort(Sort.TITLE);
        s.genres = groups(all, albumById, Group.GENRE);
        s.years = groups(all, albumById, Group.YEAR);
        s.albumArtists = groups(all, albumById, Group.ALBUM_ARTIST);
        buildTree(s, folders, chosen);

        s.songs = Collections.unmodifiableList(all);
        s.albums = Collections.unmodifiableList(albums);
        s.artists = Collections.unmodifiableList(artists);
        s.folders = Collections.unmodifiableList(folders);
        s.byId = byId;
        s.albumById = albumById;
        s.folderByPath = folderByPath;
        s.artistByKey = artistByKey;
        Log.i(TAG, "scanned " + all.size() + " songs (" + hidden + " hidden), " + albums.size() + " albums, "
                + artists.size() + " artists, " + folders.size() + " folders in " + (SystemClock.uptimeMillis() - t0) + " ms");
        return s;
    }

    /** Groups songs (already in title order) by genre, year or album artist. */
    private static List<Group> groups(List<Song> all, Map<Long, Album> albumById, int kind) {
        LinkedHashMap<String, ArrayList<Song>> bySongs = new LinkedHashMap<>();
        HashMap<String, String> names = new HashMap<>();
        for (Song s : all) {
            String name;
            if (kind == Group.GENRE) name = s.genre.isEmpty() ? "" : s.genre.trim();
            else if (kind == Group.YEAR) name = s.year > 0 ? String.valueOf(s.year) : "";
            else name = s.albumArtist;
            String key = name.toLowerCase(Locale.ROOT);
            names.putIfAbsent(key, name);
            bySongs.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }
        ArrayList<Group> out = new ArrayList<>();
        Group unknown = null;
        for (Map.Entry<String, ArrayList<Song>> e : bySongs.entrySet()) {
            ArrayList<Song> list = e.getValue();
            list.sort(Sort.ALBUM);
            LinkedHashSet<Album> set = new LinkedHashSet<>();
            for (Song s : list) { Album a = albumById.get(s.albumId); if (a != null) set.add(a); }
            ArrayList<Album> al = new ArrayList<>(set);
            al.sort(ALBUM_BY_YEAR);
            String name = names.get(e.getKey());
            boolean none = name.isEmpty();
            int year = kind == Group.YEAR && !none ? Integer.parseInt(name) : 0;
            if (none) name = kind == Group.GENRE ? "Unknown genre" : kind == Group.YEAR ? "Unknown year" : "Unknown artist";
            Group g = new Group(kind, name, year, Collections.unmodifiableList(list), Collections.unmodifiableList(al));
            if (none) unknown = g; else out.add(g);
        }
        if (kind == Group.YEAR) out.sort((a, b) -> Integer.compare(b.year, a.year));
        else out.sort((a, b) -> Text.compareKeys(a.key, b.key));
        if (unknown != null) out.add(unknown);
        return Collections.unmodifiableList(out);
    }

    /** Builds the folder tree and picks its top: the deepest folder that holds everything. */
    private static void buildTree(Scan s, List<Folder> folders, Set<String> chosen) {
        HashMap<String, FolderNode> nodes = new HashMap<>();
        FolderNode top = new FolderNode("/", "/", null);
        nodes.put("/", top);
        for (Folder f : folders) {
            FolderNode n = node(nodes, f.path);
            n.songs = f.songs;
            for (FolderNode p = n; p != null; p = p.parent) p.total += f.songs.size();
        }
        for (FolderNode n : nodes.values()) n.children.sort((a, b) -> Text.compareKeys(a.key, b.key));
        FolderNode root = top;
        // walk down to the first folder that branches, holds songs, or is a chosen music folder
        while (root.songs.isEmpty() && root.children.size() == 1 && !chosen.contains(root.path)) root = root.children.get(0);
        // Keep a lone sender visible as a named folder instead of opening it automatically.
        if (root.parent != null && s.sharedFolders.size() == 1 && s.sharedFolders.get(0).path.equals(root.path))
            root = root.parent;
        s.folderRoot = root;
        s.nodeByPath = nodes;
    }

    private static FolderNode node(HashMap<String, FolderNode> nodes, String path) {
        FolderNode n = nodes.get(path);
        if (n != null) return n;
        int slash = path.lastIndexOf('/');
        String parentPath = slash > 0 ? path.substring(0, slash) : "/";
        FolderNode parent = node(nodes, parentPath);
        n = new FolderNode(path, path.substring(slash + 1), parent);
        parent.children.add(n);
        nodes.put(path, n);
        return n;
    }
}
