package dev.player.updates;

public class ReleaseTest {
    public static void main(String[] args) {
        if (Release.code("v1.0.0") != 1000000 || Release.code("v2.10.3") != 2010003
                || Release.code("v1.10.0") <= Release.code("v1.9.99"))
            throw new AssertionError("version order");
        for (String tag : new String[]{"", "latest", "v1.2", "v1.2.3-rc1", "v1.02.1", "v1.1000.0",
                "v1.0.0/../x", "https://example.com", "v999999999.0.0"}) {
            if (Release.code(tag) != 0) throw new AssertionError(tag);
        }
        if (!Release.download("v1.2.3").endsWith("/releases/download/v1.2.3/Muse.apk"))
            throw new AssertionError("download URL");
        System.out.println("Stable release tags and download links passed");
    }
}
