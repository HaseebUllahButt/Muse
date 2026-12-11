package dev.player.lyrics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Looks up lyrics on LRCLIB (lrclib.net, free, no key). Blocking: call on a background thread.
 * Sends only the song's artist, title, album and length, with a generic User-Agent.
 */
final class LrcLib {
    private LrcLib() {}

    private static final String BASE = "https://lrclib.net/api/";
    private static final String USER_AGENT = "Player/1.0";
    private static final int CONNECT_TIMEOUT_MS = 8000, READ_TIMEOUT_MS = 12000;
    private static final int MAX_BODY = 4 << 20;
    /** Allowed difference between our length and LRCLIB's, in seconds. */
    private static final int DURATION_SLACK_S = 4;

    /** Debug hook for the test screen: pretend the network is down. */
    static volatile boolean simulateOffline;

    /** A match. synced or plain may be null; instrumental means "no words, on purpose". */
    static final class Hit {
        String synced, plain;
        boolean instrumental;

        /** Best text to keep: synced if present. */
        String text() { return notBlank(synced) ? synced : plain; }
    }

    /**
     * Finds lyrics. artist/album may be null when unknown; durationS 0 when unknown.
     * Returns null when LRCLIB has nothing; throws IOException when it cannot be reached.
     */
    static Hit find(String artist, String title, String album, int durationS) throws IOException {
        if (simulateOffline) throw new IOException("offline (simulated)");
        if (!notBlank(title)) return null;
        String cleanTitle = cleanTitle(title);
        String mainArtist = artist == null ? null : mainArtist(artist);

        // 1. Exact lookup (needs everything).
        if (notBlank(artist) && notBlank(album) && durationS > 0) {
            Hit h = get(artist, title, album, durationS);
            if (h != null) return h;
        }
        // 2. Searches, from strict to loose.
        Set<String> tried = new LinkedHashSet<>();
        List<String> queries = new ArrayList<>();
        if (notBlank(artist)) {
            queries.add("track_name=" + enc(title) + "&artist_name=" + enc(artist));
            queries.add("track_name=" + enc(cleanTitle) + "&artist_name=" + enc(mainArtist));
        } else {
            // Titles taken from file names often look like "Artist - Title".
            int dash = cleanTitle.indexOf(" - ");
            if (dash > 0) queries.add("track_name=" + enc(cleanTitle.substring(dash + 3)) + "&artist_name=" + enc(cleanTitle.substring(0, dash)));
            queries.add("q=" + enc(cleanTitle));
        }
        for (String q : queries) {
            if (!tried.add(q)) continue;
            Hit h = search(q, durationS, artist != null);
            if (h != null) return h;
        }
        return null;
    }

    private static Hit get(String artist, String title, String album, int durationS) throws IOException {
        String url = BASE + "get?artist_name=" + enc(artist) + "&track_name=" + enc(title)
                + "&album_name=" + enc(album) + "&duration=" + durationS;
        Response r = http(url);
        if (r.code == 404) return null;
        if (r.code != 200) throw new IOException("HTTP " + r.code);
        try {
            return hit(new JSONObject(r.body));
        } catch (JSONException e) {
            return null;
        }
    }

    private static Hit search(String query, int durationS, boolean artistKnown) throws IOException {
        Response r = http(BASE + "search?" + query);
        if (r.code == 404) return null;
        if (r.code != 200) throw new IOException("HTTP " + r.code);
        JSONArray arr;
        try {
            arr = new JSONArray(r.body);
        } catch (JSONException e) {
            return null;
        }
        Hit best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < Math.min(arr.length(), 30); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Hit h = hit(o);
            if (h == null) continue;
            double d = o.optDouble("duration", 0);
            int diff = durationS > 0 && d > 0 ? (int) Math.round(Math.abs(d - durationS)) : -1;
            // Without a known artist, only trust a close length match.
            if (durationS > 0 && (diff < 0 || diff > DURATION_SLACK_S)) {
                if (!artistKnown || diff > 20 || diff < 0) continue;
            }
            int score = (notBlank(h.synced) ? 100 : 0) - (diff < 0 ? 10 : diff * 8) - i;
            if (score > bestScore) { bestScore = score; best = h; }
        }
        return best;
    }

    private static Hit hit(JSONObject o) {
        Hit h = new Hit();
        h.synced = str(o, "syncedLyrics");
        h.plain = str(o, "plainLyrics");
        h.instrumental = o.optBoolean("instrumental", false);
        if (!notBlank(h.synced) && !notBlank(h.plain) && !h.instrumental) return null;
        return h;
    }

    private static String str(JSONObject o, String k) {
        if (o.isNull(k)) return null;
        String s = o.optString(k, null);
        return notBlank(s) ? s : null;
    }

    // ---------------------------------------------------------------- names

    /** Drops video/quality noise: "(Official Video)", "[HD]", "(256k)", "｜ Channel", underscores... */
    static String cleanTitle(String t) {
        String s = t.replace('_', ' ');
        s = s.replaceAll("(?i)\\.(mp3|m4a|flac|opus|ogg|wav)$", "");
        s = s.replaceAll("[｜|].*$", "");
        s = s.replaceAll("(?i)[(\\[][^)\\]]*(official|video|audio|lyric|visuali[sz]er|\\bhd\\b|\\b4k\\b|\\d+k\\)|full version|remaster)[^)\\]]*[)\\]]", " ");
        s = s.replaceAll("(?i)\\(\\d+k\\)", " ");
        s = s.replaceAll("(?i)\\s(feat\\.?|ft\\.?)\\s.*$", "");
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? t.trim() : s;
    }

    /** First artist of "A, B & C" / "A feat. B" / "A; B". */
    static String mainArtist(String a) {
        String s = a.split("(?i)\\s*(,|;|&|/|\\sx\\s|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sand\\s)\\s*")[0].trim();
        return s.isEmpty() ? a.trim() : s;
    }

    // ---------------------------------------------------------------- http

    private static final class Response {
        int code;
        String body;
    }

    private static Response http(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept", "application/json");
            c.setUseCaches(false);
            Response r = new Response();
            r.code = c.getResponseCode();
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            r.body = in == null ? "" : readAll(in);
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) {
                o.write(buf, 0, n);
                if (o.size() > MAX_BODY) throw new IOException("response too large");
            }
            return o.toString("UTF-8");
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s.trim(), StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            return "";
        }
    }

    static boolean notBlank(String s) { return s != null && !s.trim().isEmpty(); }

    static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
