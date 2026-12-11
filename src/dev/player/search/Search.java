package dev.player.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.player.library.Album;
import dev.player.library.Artist;
import dev.player.library.FolderNode;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.library.Text;
import dev.player.playlists.Playlist;

/**
 * Library search. Ignores case and accents. Every word of the query must match. A match at the start of the name
 * ranks first, then at the start of any word, then anywhere inside. Song titles rank above artist or album hits.
 */
public final class Search {
    private Search() {}

    /** Grouped results, best first. */
    public static final class Results {
        public final String query;
        public final List<Song> songs = new ArrayList<>();
        public final List<Album> albums = new ArrayList<>();
        public final List<Artist> artists = new ArrayList<>();
        public final List<FolderNode> folders = new ArrayList<>();
        public final List<Playlist> playlists = new ArrayList<>();
        /** Songs that matched before the cut-off. */
        public int songTotal;
        Results(String q) { query = q; }
        public boolean isEmpty() {
            return songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && folders.isEmpty() && playlists.isEmpty();
        }
    }

    private static final int NO = Integer.MAX_VALUE;

    /** Runs a search; maxSongs caps the song group, maxOther the others. */
    public static Results run(String query, Library lib, List<Playlist> playlists, int maxSongs, int maxOther) {
        Results r = new Results(query);
        String[] tokens = tokens(query);
        if (tokens.length == 0) return r;

        ArrayList<Hit<Song>> songs = new ArrayList<>();
        for (Song s : lib.songs()) {
            int sc = 0;
            for (String t : tokens) {
                int best = match(s.titleKey, t);
                if (best == NO) { int a = match(s.artistKey, t); if (a != NO) best = a + 3; }
                if (best == NO) { int a = match(s.albumKey, t); if (a != NO) best = a + 4; }
                if (best == NO) { sc = NO; break; }
                sc += best;
            }
            if (sc != NO) songs.add(new Hit<>(s, sc, s.titleKey));
        }
        r.songTotal = songs.size();
        take(songs, r.songs, maxSongs);

        ArrayList<Hit<Album>> albums = new ArrayList<>();
        for (Album a : lib.albums()) {
            int sc = score(tokens, a.key, a.artistKey);
            if (sc != NO) albums.add(new Hit<>(a, sc, a.key));
        }
        take(albums, r.albums, maxOther);

        ArrayList<Hit<Artist>> artists = new ArrayList<>();
        for (Artist a : lib.artists()) {
            int sc = score(tokens, a.key, null);
            if (sc != NO) artists.add(new Hit<>(a, sc, a.key));
        }
        take(artists, r.artists, maxOther);

        ArrayList<Hit<FolderNode>> folders = new ArrayList<>();
        FolderNode root = lib.folderRoot();
        if (root != null) collectFolders(root, tokens, folders);
        take(folders, r.folders, maxOther);

        ArrayList<Hit<Playlist>> lists = new ArrayList<>();
        for (Playlist p : playlists) {
            String k = Text.fold(p.name());
            int sc = score(tokens, k, null);
            if (sc != NO) lists.add(new Hit<>(p, sc, k));
        }
        take(lists, r.playlists, maxOther);
        return r;
    }

    private static void collectFolders(FolderNode n, String[] tokens, List<Hit<FolderNode>> out) {
        for (FolderNode c : n.children) {
            int sc = score(tokens, c.key, null);
            if (sc != NO) out.add(new Hit<>(c, sc, c.key));
            collectFolders(c, tokens, out);
        }
    }

    /** Folded words of a query. */
    public static String[] tokens(String query) {
        String f = Text.fold(query == null ? "" : query).trim();
        if (f.isEmpty()) return new String[0];
        return f.split("\\s+");
    }

    /** Score for a name with an optional second field (worse by 3); NO when a word does not match. */
    private static int score(String[] tokens, String main, String second) {
        int sc = 0;
        for (String t : tokens) {
            int best = match(main, t);
            if (best == NO && second != null) { int a = match(second, t); if (a != NO) best = a + 3; }
            if (best == NO) return NO;
            sc += best;
        }
        return sc;
    }

    /** 0 = text starts with token, 1 = a word starts with it, 2 = found inside a word, NO = absent. */
    static int match(String text, String token) {
        if (text == null || text.isEmpty()) return NO;
        int i = text.indexOf(token);
        if (i < 0) return NO;
        if (i == 0) return 0;
        for (; i >= 0; i = text.indexOf(token, i + 1)) {
            if (!Character.isLetterOrDigit(text.charAt(i - 1))) return 1;
        }
        return 2;
    }

    private static final class Hit<T> {
        final T item; final int score; final String key;
        Hit(T item, int score, String key) { this.item = item; this.score = score; this.key = key; }
    }

    private static <T> void take(List<Hit<T>> hits, List<T> out, int max) {
        Collections.sort(hits, (a, b) -> {
            int c = Integer.compare(a.score, b.score);
            if (c == 0) c = Integer.compare(a.key.length(), b.key.length());
            return c != 0 ? c : a.key.compareTo(b.key);
        });
        for (int i = 0; i < hits.size() && i < max; i++) out.add(hits.get(i).item);
    }
}
