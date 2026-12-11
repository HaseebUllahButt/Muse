package dev.player.art;

import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds a cover online: iTunes Search first, then Deezer. Blocking: call on a background thread.
 * Sends only the song's title and artist, with a generic User-Agent. No keys, no personal data.
 */
public final class OnlineArt {
    private OnlineArt() {}

    /** What a lookup gave. */
    public static final class Result {
        /** The image file bytes (JPEG/PNG), or null. */
        public final byte[] image;
        /** True when nothing was found for sure; false with no image means "could not ask, try later". */
        public final boolean notFound;
        /** Where the match came from, for logs. */
        public final String source;

        Result(byte[] image, boolean notFound, String source) {
            this.image = image;
            this.notFound = notFound;
            this.source = source;
        }

        public boolean found() { return image != null; }
    }

    private static final String USER_AGENT = "MusicPlayer/1.0";
    private static final int CONNECT_TIMEOUT_MS = 8000, READ_TIMEOUT_MS = 10000;
    private static final int MAX_JSON = 1 << 20, MAX_IMAGE = 6 << 20;
    /** iTunes allows about 20 searches a minute; after a "too many" answer, skip it for a while. */
    private static final long ITUNES_PAUSE_MS = 90_000;
    private static volatile long itunesPausedUntil;

    /** Thrown when a service cannot be asked right now (offline, busy, odd reply). */
    private static final class Busy extends IOException {
        Busy(String m) { super(m); }
    }

    /**
     * Looks up a cover.
     * @param artist null when unknown
     * @param album null when unknown
     * @param rawName the file name without extension (helps confirm the artist when it is unknown)
     */
    public static Result find(String title, String artist, String album, int durationMs, String rawName) {
        if (title == null || title.trim().isEmpty()) return new Result(null, true, "none");
        boolean askedAll = true;
        // 1. iTunes
        if (System.currentTimeMillis() >= itunesPausedUntil) {
            try {
                ArtMatch.Candidate c = ArtMatch.pick(title, artist, album, durationMs, rawName,
                        itunes(term(title, artist)));
                if (c != null) {
                    byte[] img = download(c.imageUrl);
                    if (img != null) return new Result(img, false, "itunes: " + c);
                    askedAll = false;
                }
            } catch (IOException e) {
                askedAll = false;
            }
        } else askedAll = false;
        // 2. Deezer
        try {
            ArtMatch.Candidate c = ArtMatch.pick(title, artist, album, durationMs, rawName, deezer(title, artist));
            if (c != null) {
                byte[] img = download(c.imageUrl);
                if (img != null) return new Result(img, false, "deezer: " + c);
                askedAll = false;
            }
        } catch (IOException e) {
            askedAll = false;
        }
        return new Result(null, askedAll, "none");
    }

    private static String term(String title, String artist) {
        String t = ArtMatch.queryTitle(title);
        return artist == null ? t : ArtMatch.firstArtist(artist) + " " + t;
    }

    // ---------------------------------------------------------------- iTunes

    private static List<ArtMatch.Candidate> itunes(String term) throws IOException {
        String url = "https://itunes.apple.com/search?term=" + enc(term) + "&entity=song&limit=5";
        Http r = http(url, MAX_JSON);
        if (r.code == 403 || r.code == 429) {
            itunesPausedUntil = System.currentTimeMillis() + ITUNES_PAUSE_MS;
            throw new Busy("itunes " + r.code);
        }
        if (r.code != 200) throw new Busy("itunes " + r.code);
        List<ArtMatch.Candidate> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONObject(text(r.body)).optJSONArray("results");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String art = o.optString("artworkUrl100", "");
                if (art.isEmpty()) continue;
                art = art.replace("100x100bb", "600x600bb");
                out.add(new ArtMatch.Candidate(o.optString("trackName"), o.optString("artistName"),
                        o.optString("collectionName"), o.optInt("trackTimeMillis", 0), art));
            }
        } catch (Exception e) {
            throw new Busy("itunes reply");
        }
        return out;
    }

    // ---------------------------------------------------------------- Deezer

    private static List<ArtMatch.Candidate> deezer(String title, String artist) throws IOException {
        String t = ArtMatch.queryTitle(title).replace("\"", "");
        String q = artist == null ? "track:\"" + t + "\""
                : "artist:\"" + ArtMatch.firstArtist(artist).replace("\"", "") + "\" track:\"" + t + "\"";
        List<ArtMatch.Candidate> out = deezerSearch(q);
        // The fielded search often returns nothing; a plain search finds the same songs.
        if (out.isEmpty()) out = deezerSearch(artist == null ? t : ArtMatch.firstArtist(artist) + " " + t);
        return out;
    }

    private static List<ArtMatch.Candidate> deezerSearch(String q) throws IOException {
        Http r = http("https://api.deezer.com/search?q=" + enc(q) + "&limit=10", MAX_JSON);
        if (r.code != 200) throw new Busy("deezer " + r.code);
        List<ArtMatch.Candidate> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(text(r.body));
            if (root.has("error")) throw new Busy("deezer error");
            JSONArray arr = root.optJSONArray("data");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                JSONObject album = o.optJSONObject("album"), artist = o.optJSONObject("artist");
                if (album == null) continue;
                String art = album.optString("cover_xl", "");
                if (art.contains("1000x1000")) art = art.replace("1000x1000", "600x600");
                else if (art.isEmpty()) art = album.optString("cover_big", "");
                if (art.isEmpty()) continue;
                out.add(new ArtMatch.Candidate(o.optString("title"), artist == null ? "" : artist.optString("name"),
                        album.optString("title"), o.optInt("duration", 0) * 1000, art));
            }
        } catch (Busy b) {
            throw b;
        } catch (Exception e) {
            throw new Busy("deezer reply");
        }
        return out;
    }

    // ---------------------------------------------------------------- HTTP

    /** Downloads an image; null if it is not a real picture of a useful size. */
    private static byte[] download(String url) throws IOException {
        if (!url.startsWith("https://")) return null;
        Http r = http(url, MAX_IMAGE);
        if (r.code != 200) throw new Busy("image " + r.code);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(r.body, 0, r.body.length, o);
        return o.outWidth >= 100 && o.outHeight >= 100 ? r.body : null;
    }

    private static final class Http {
        int code;
        byte[] body;
    }

    private static Http http(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setInstanceFollowRedirects(true);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            Http r = new Http();
            r.code = c.getResponseCode();
            if (r.code != 200) return r;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > max) throw new Busy("too big");
                }
                r.body = out.toByteArray();
            }
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static String text(byte[] b) { return new String(b, StandardCharsets.UTF_8); }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }
}
