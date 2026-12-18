package dev.player.updates;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Network;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Keep one verified GitHub release in Muse's private cache. Run on the update worker. */
final class UpdateFile {
    private static final long LIMIT = dev.player.huddle.core.Files.MAX_UPDATE;

    static File file(Context c, String tag) {
        return new File(c.getCacheDir(), "updates/Muse-" + Release.code(tag) + ".apk");
    }

    static void clean(Context c, String keep) {
        File current = file(c, keep);
        File[] files = current.getParentFile().listFiles();
        if (files != null) for (File f : files) if (!f.equals(current)) f.delete();
    }

    static boolean verified(Context c, File apk, String tag) throws Exception {
        PackageManager pm = c.getPackageManager();
        // Android 10 only collects archive certificates when GET_SIGNATURES is also present.
        int flags = PackageManager.GET_SIGNATURES;
        if (Build.VERSION.SDK_INT >= 28) flags |= PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo current = pm.getPackageInfo(c.getPackageName(), flags);
        PackageInfo next = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (next == null || !current.packageName.equals(next.packageName)
                || next.versionCode != Release.code(tag) || next.versionCode <= current.versionCode
                || !tag.equals("v" + next.versionName) || next.applicationInfo == null
                || next.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT) return false;
        if (Build.VERSION.SDK_INT < 28)
            return current.signatures != null && current.signatures.length > 0
                    && Arrays.equals(current.signatures, next.signatures);
        if (next.signingInfo == null || current.signingInfo == null || next.getLongVersionCode() != next.versionCode)
            return false;
        var signers = current.signingInfo.getApkContentsSigners();
        return signers != null && signers.length > 0
                && Arrays.equals(signers, next.signingInfo.getApkContentsSigners());
    }

    static File obtain(Context c, String tag, Network wifi, BooleanSupplier active) throws Exception {
        File ready = file(c, tag);
        if (ready.isFile()) {
            if (verified(c, ready, tag)) return ready;
            ready.delete();
        }
        File dir = ready.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No space for update");
        File temp = new File(dir, "download.apk");
        try {
            download(tag, wifi, active, temp);
            String expected = Updates.digest(c, tag);
            if (!expected.isEmpty() && !expected.equals(sha256(temp))) throw new IOException("Checksum mismatch");
            if (!verified(c, temp, tag)) throw new IOException("Invalid Muse update");
            if (!active.getAsBoolean() || !temp.renameTo(ready)) throw new IOException("Cannot save update");
            clean(c, tag);
            return ready;
        } finally { temp.delete(); }
    }

    static String sha256(File file) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var in = new FileInputStream(file)) {
            byte[] block = new byte[65536];
            for (int n; (n = in.read(block)) != -1;) digest.update(block, 0, n);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest()) hex.append(Integer.toHexString((b & 255) + 256).substring(1));
        return hex.toString();
    }

    private static void download(String tag, Network wifi, BooleanSupplier active, File temp) throws IOException {
        URL url = new URL(Release.download(tag));
        for (int redirects = 0; redirects <= 4; redirects++) {
            if (!active.getAsBoolean()) throw new IOException("Stopped");
            HttpURLConnection conn = (HttpURLConnection) (wifi == null ? url.openConnection() : wifi.openConnection(url));
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(45000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "Muse-Android");
            try {
                int status = conn.getResponseCode();
                if (status == 302 || status == 301 || status == 307 || status == 308) {
                    url = new URL(url, conn.getHeaderField("Location"));
                    if (!Release.trusted(url)) throw new IOException("Unexpected update site");
                    continue;
                }
                long size = conn.getContentLengthLong();
                if (status != 200 || size <= 0 || size > LIMIT) throw new IOException("Invalid download");
                try (var in = conn.getInputStream(); var out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[65536];
                    long bytes = 0;
                    for (int n; (n = in.read(buffer)) != -1;) {
                        bytes += n;
                        if (!active.getAsBoolean() || bytes > size) throw new IOException("Stopped");
                        out.write(buffer, 0, n);
                    }
                    if (bytes != size) throw new IOException("Incomplete download");
                }
                return;
            } finally { conn.disconnect(); }
        }
        throw new IOException("Too many redirects");
    }
}
