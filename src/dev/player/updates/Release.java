package dev.player.updates;

/** Stable GitHub tags and Android codes use the same ordering. */
public final class Release {
    static final String REPO = "HaseebUllahButt/Muse";
    static final String SITE = "https://github.com/" + REPO + "/releases";
    // A preview is never offered unless its release notes explicitly opt in.
    static int rollout(String notes) {
        var match = java.util.regex.Pattern.compile("<!-- muse-rollout:([1-9][0-9]?) -->").matcher(notes);
        return match.find() ? Integer.parseInt(match.group(1)) : 0;
    }

    static boolean eligible(int bucket, int percent, boolean urgent) {
        if (bucket < 0 || bucket >= 100 || percent < 0 || percent > 100 || urgent && percent != 100)
            throw new IllegalArgumentException("Invalid rollout");
        return bucket < percent;
    }

    static final String APK = "Muse.apk";

    static boolean trusted(java.net.URL url) {
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && ("github.com".equals(url.getHost()) || "release-assets.githubusercontent.com".equals(url.getHost())
                    || "objects.githubusercontent.com".equals(url.getHost()));
    }

    static int code(String tag) {
        if (tag == null || !tag.matches("v[1-9][0-9]{0,2}([.](0|[1-9][0-9]{0,2})){2}")) return 0;
        String[] parts = tag.substring(1).split("[.]");
        return Integer.parseInt(parts[0]) * 1000000 + Integer.parseInt(parts[1]) * 1000
                + Integer.parseInt(parts[2]);
    }

    static String download(String tag) {
        if (code(tag) == 0) throw new IllegalArgumentException("Invalid release");
        return SITE + "/download/" + tag + "/" + APK;
    }

    /** Accept only the exact URL Muse would build for a stable release. */
    static String tagFromDownload(String location) {
        String prefix = SITE + "/download/";
        if (location == null || !location.startsWith(prefix)) return null;
        int end = location.indexOf('/', prefix.length());
        if (end < 0) return null;
        String tag = location.substring(prefix.length(), end);
        return code(tag) > 0 && download(tag).equals(location) ? tag : null;
    }
}
