package dev.player.updates;

public class ReleaseTest {
    public static void main(String[] args) throws Exception {
        if (Release.code("v1.0.0") != 1000000 || Release.code("v2.10.3") != 2010003
                || Release.code("v1.10.0") <= Release.code("v1.9.99"))
            throw new AssertionError("version order");
        for (String tag : new String[]{"", "latest", "v1.2", "v1.2.3-rc1", "v1.02.1", "v1.1000.0",
                "v1.0.0/../x", "https://example.com", "v999999999.0.0"}) {
            if (Release.code(tag) != 0) throw new AssertionError(tag);
        }
        if (!Release.download("v1.2.3").endsWith("/releases/download/v1.2.3/Muse.apk"))
            throw new AssertionError("download URL");
        String url = Release.download("v1.1.8");
        if (!"v1.1.8".equals(Release.tagFromDownload(url))) throw new AssertionError("latest download");
        for (String bad : new String[]{null, "", url.replace("github.com", "example.com"),
                url.replace("https:", "http:"), url.replace("Muse/", "Other/"), url + ".sha256",
                url.replace("v1.1.8", "v1.1.8-beta"), url.replace("v1.1.8", "../v1.1.8"),
                url.replace("/Muse.apk", ""), url + "?test"}) {
            if (Release.tagFromDownload(bad) != null) throw new AssertionError(bad);
        }
        if (!Release.trusted(new java.net.URL(url))
                || !Release.trusted(new java.net.URL("https://release-assets.githubusercontent.com/a?sig=abc")))
            throw new AssertionError("GitHub asset");
        for (String bad : new String[]{"http://github.com/a", "https://github.com.example.com/",
                "https://github.com@elsewhere.com/a", "https://github.com:8443/a", "file:///fake.apk"})
            if (Release.trusted(new java.net.URL(bad))) throw new AssertionError(bad);
        for (int bucket = 0; bucket < 100; bucket++) {
            if (Release.eligible(bucket, 0, false) || !Release.eligible(bucket, 100, true)
                    || Release.eligible(bucket, 15, false) != (bucket < 15)) throw new AssertionError("Rollout");
        }
        try { Release.eligible(1, 50, true); throw new AssertionError("Partial urgent release"); }
        catch (IllegalArgumentException expected) { }
        if (Release.rollout("preview") != 0 || Release.rollout("<!-- muse-rollout:15 -->") != 15
                || Release.rollout("<!-- muse-rollout:101 -->") != 0) throw new AssertionError("Preview opt-in");
        System.out.println("Stable release tags and download links passed");
    }
}
