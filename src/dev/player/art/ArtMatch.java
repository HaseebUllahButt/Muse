package dev.player.art;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Picks the search result that is surely the same song, or none. Plain Java (no Android), so it can be
 * tested on a laptop. Rule of thumb: when in doubt, pick nothing; a missing cover beats a wrong one.
 */
public final class ArtMatch {
    private ArtMatch() {}

    /** One search result. durationMs is 0 when the service did not say. */
    public static final class Candidate {
        public final String title, artist, album, imageUrl;
        public final int durationMs;

        public Candidate(String title, String artist, String album, int durationMs, String imageUrl) {
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.album = album == null ? "" : album;
            this.durationMs = durationMs;
            this.imageUrl = imageUrl;
        }

        @Override public String toString() { return artist + " - " + title + " [" + album + "] " + durationMs / 1000 + "s"; }
    }

    /** With a known artist and an exact title, lengths may differ this much (video rips add intros). */
    static final int SLACK_KNOWN_MS = 30_000;
    /** With no artist, the length must agree closely. */
    static final int SLACK_UNKNOWN_MS = 3_000;

    /** Words that mark a different recording; a result with one the song lacks is not the same song. */
    private static final String[] VERSION_WORDS = {
            "live", "remix", "instrumental", "karaoke", "acoustic", "cover", "slowed", "reverb", "sped up",
            "nightcore", "lofi", "lo fi", "demo", "unplugged", "reprise", "piano version", "tribute",
            "made popular by", "in the style of", "backing track", "performance track", "8d audio"};

    /**
     * The best safe match, or null.
     * @param title  the song's title (for untagged files, the cleaned-up name)
     * @param artist the song's artist, or null when unknown
     * @param album  the song's album, or null when unknown
     * @param durationMs the song's length, 0 when unknown
     * @param rawName extra text known to belong to the song (file name), used to confirm the artist when unknown
     */
    public static Candidate pick(String title, String artist, String album, int durationMs, String rawName,
                                 List<Candidate> results) {
        if (results == null || results.isEmpty() || blank(title)) return null;
        String songText = fold(title + " " + (artist == null ? "" : artist) + " " + (album == null ? "" : album)
                + " " + (rawName == null ? "" : rawName));
        Candidate best = null;
        long bestScore = Long.MIN_VALUE;
        Set<String> unknownArtistPicks = new HashSet<>();
        Set<String> unknownArtistImages = new HashSet<>();
        for (int i = 0; i < results.size(); i++) {
            Candidate c = results.get(i);
            if (c.imageUrl == null || c.imageUrl.isEmpty()) continue;
            if (differentVersion(songText, fold(c.title + " " + c.artist + " " + c.album))) continue;
            int diff = durationMs > 0 && c.durationMs > 0 ? Math.abs(durationMs - c.durationMs) : -1;
            long score;
            if (!blank(artist)) {
                boolean straight = sameTitle(title, c.title) && sameArtist(artist, c.artist);
                // Untagged "Title - Artist" names are sometimes split the wrong way round.
                boolean swapped = !straight && sameTitle(artist, c.title) && sameArtist(title, c.artist);
                if (!straight && !swapped) continue;
                if (diff > SLACK_KNOWN_MS) continue;
                score = 1000 - (diff < 0 ? 5_000 : diff) / 100 - i;
            } else {
                // No artist: the title must match exactly and the length closely, or the result's
                // artist must appear in the file name.
                boolean titleOk = sameTitle(title, c.title) || titleSegmentMatches(title, c.title);
                if (!titleOk) continue;
                boolean artistInName = artistMentioned(c.artist, rawName == null ? title : rawName + " " + title);
                if (artistInName) {
                    if (diff > SLACK_KNOWN_MS) continue;
                    score = 900 - (diff < 0 ? 5_000 : diff) / 100 - i;
                } else {
                    if (diff < 0 || diff > SLACK_UNKNOWN_MS) continue;
                    if (!sameTitle(title, c.title) || wordCount(core(title)) < 2) continue;
                    score = 500 - diff / 100 - i;
                    unknownArtistPicks.add(compact(firstArtist(c.artist)));
                    unknownArtistImages.add(c.imageUrl);
                }
            }
            if (score > bestScore) { bestScore = score; best = c; }
        }
        // Several different artists fit a bare title: too risky.
        if (best != null && bestScore < 900 && unknownArtistPicks.size() > 1 && unknownArtistImages.size() > 1) return null;
        return best;
    }

    // ---------------------------------------------------------------- titles

    private static final Pattern BRACKETS = Pattern.compile("[(\\[{][^)\\]}]*[)\\]}]");
    private static final Pattern FEAT = Pattern.compile("(?i)\\s(feat\\.?|ft\\.?|featuring)\\s.*$");
    private static final Pattern DASH_SUFFIX = Pattern.compile(
            "(?i)\\s[-–—]\\s[^-–—]*(remaster|version|edit|mono|stereo|from |single|original|mix|bonus)[^-–—]*$");
    private static final Pattern LEAD_NUMBER = Pattern.compile("^\\d{1,3}\\s*[-.]?\\s+");
    private static final Pattern BAR = Pattern.compile("\\s*[｜|]\\s*");

    /** The title without brackets, "feat." parts, "- 2011 Remaster" style tails and punctuation, folded. */
    public static String core(String title) {
        if (title == null) return "";
        String s = title.replace('_', ' ');
        s = BAR.split(s)[0];
        s = BRACKETS.matcher(s).replaceAll(" ");
        s = FEAT.matcher(s).replaceAll("");
        String before;
        do { before = s; s = DASH_SUFFIX.matcher(s).replaceAll(""); } while (!s.equals(before));
        s = LEAD_NUMBER.matcher(s.trim()).replaceAll("");
        String f = words(fold(s));
        return f.isEmpty() ? words(fold(title)) : f;
    }

    /** Text to search for: the title without brackets, video noise or a "｜ channel" tail. */
    public static String queryTitle(String title) {
        if (title == null) return "";
        String s = title.replace('_', ' ');
        s = BAR.split(s)[0];
        s = BRACKETS.matcher(s).replaceAll(" ");
        s = FEAT.matcher(s).replaceAll("");
        s = LEAD_NUMBER.matcher(s.trim()).replaceAll("");
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? title.trim() : s;
    }

    static boolean sameTitle(String a, String b) {
        String x = compact(core(a)), y = compact(core(b));
        return !x.isEmpty() && x.equals(y);
    }

    /** "Chan Kithan ｜ Ali Sethi" or "Coke Studio ｜ Mehram ｜ ...": one of the pieces is the result's title. */
    private static boolean titleSegmentMatches(String songTitle, String candTitle) {
        String want = compact(core(candTitle));
        if (want.length() < 3) return false;
        for (String part : BAR.split(songTitle.replace('_', ' '))) {
            if (compact(core(part)).equals(want)) return true;
        }
        return false;
    }

    private static boolean differentVersion(String songText, String candText) {
        String s = " " + words(songText) + " ", c = " " + words(candText) + " ";
        for (String w : VERSION_WORDS) {
            String k = " " + w + " ";
            if (c.contains(k) && !s.contains(k)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- artists

    private static final Pattern ARTIST_SPLIT = Pattern.compile(
            "(?i)\\s*(,|&|/|;|\\+|\\sx\\s|\\sand\\s|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sfeaturing\\s|\\swith\\s|\\svs\\.?\\s)\\s*");

    /** True when the two artist strings share at least one artist. */
    static boolean sameArtist(String a, String b) {
        List<String> x = artists(a), y = artists(b);
        for (String p : x) for (String q : y) if (p.equals(q)) return true;
        // "The Smiths" vs "Smiths"
        for (String p : x) for (String q : y) {
            if (stripThe(p).equals(stripThe(q)) && !stripThe(p).isEmpty()) return true;
        }
        return false;
    }

    private static boolean artistMentioned(String candArtist, String text) {
        String t = compact(fold(text));
        for (String a : artists(candArtist)) if (a.length() >= 4 && t.contains(a)) return true;
        return false;
    }

    private static final Pattern CHANNEL_TAIL = Pattern.compile("(?i)(\\s*-\\s*topic|vevo|\\s+official)\\s*$");

    static List<String> artists(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        s = CHANNEL_TAIL.matcher(s.trim()).replaceAll("");
        for (String p : ARTIST_SPLIT.split(s)) {
            String c = compact(fold(p));
            if (!c.isEmpty()) out.add(c);
        }
        return out;
    }

    /** The first artist of a list ("A, B & C" -> "A"), as written. */
    public static String firstArtist(String s) {
        if (s == null) return "";
        String[] parts = ARTIST_SPLIT.split(CHANNEL_TAIL.matcher(s.trim()).replaceAll(""));
        return parts.length == 0 ? s.trim() : parts[0].trim();
    }

    private static String stripThe(String compact) {
        return compact.startsWith("the") && compact.length() > 5 ? compact.substring(3) : compact;
    }

    // ---------------------------------------------------------------- text

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    /** Lower case, no accents, "&" as "and". */
    static String fold(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKD);
        n = MARKS.matcher(n).replaceAll("").toLowerCase(Locale.ROOT);
        return n.replace("&", " and ").replace('’', '\'').replace("'", "");
    }

    /** Letters and digits separated by single spaces. */
    static String words(String s) {
        StringBuilder b = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                if (space && b.length() > 0) b.append(' ');
                space = false;
                b.appendCodePoint(cp);
            } else space = true;
        }
        return b.toString();
    }

    private static int wordCount(String coreText) { return coreText.isEmpty() ? 0 : coreText.split(" ").length; }

    /** Letters and digits only. */
    static String compact(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) b.appendCodePoint(cp);
        }
        return b.toString();
    }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
}
