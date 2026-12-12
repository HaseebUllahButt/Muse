package dev.player.updates;

/** Stable GitHub tags and Android codes use the same ordering. */
public final class Release {
    static final String REPO = "HaseebUllahButt/Muse";
    static final String SITE = "https://github.com/" + REPO + "/releases";
    static final String APK = "Muse.apk";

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
}
