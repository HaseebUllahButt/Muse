package dev.player.updates;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

import dev.player.Prefs;
import dev.player.huddle.Huddle;
import dev.player.huddle.core.Diag;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Android runs a new version uncompiled, about half as fast, until the phone charges overnight.
 * Up to Android 12 an app can ask for the compile itself. From Android 12 the updater can send a list of
 * code to compile during the install (see tools/speed-list.py). Other installs leave the list for the night.
 */
public final class FullSpeed extends BroadcastReceiver {
    private static final String DONE = "full_speed_for";
    private static final AtomicBoolean running = new AtomicBoolean();

    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
        PendingResult result = goAsync();
        prepare(c, result::finish);
    }

    /** Runs once for each installed version, in the background. */
    public static void prepare(Context context, Runnable done) {
        Context c = context.getApplicationContext();
        long version;
        try { version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { version = 0; }
        // The work can disturb the timing between phones, so a Huddle comes first.
        if (Prefs.get(c).getLong(DONE, 0) == version || Huddle.active() || !running.compareAndSet(false, true)) {
            if (done != null) done.run();
            return;
        }
        final long installed = version;
        Thread worker = new Thread(() -> {
            long start = SystemClock.elapsedRealtime();
            try {
                String result = Build.VERSION.SDK_INT <= 32 ? compile(c) : "";
                if (!result.startsWith("Success") && Build.VERSION.SDK_INT >= 31) result = leaveList(c);
                Diag.log("update", "full speed: " + result + " in " + (SystemClock.elapsedRealtime() - start) + " ms");
            } catch (IOException | RuntimeException e) {
                Diag.log("update", "full speed failed: " + e);
            } finally {
                Prefs.get(c).edit().putLong(DONE, installed).apply();
                running.set(false);
                if (done != null) done.run();
            }
        }, "full-speed");
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    private static String compile(Context c) throws IOException {
        Process p = new ProcessBuilder("/system/bin/cmd", "package", "compile", "-m", "speed", c.getPackageName())
                .redirectErrorStream(true).start();
        try (InputStream in = p.getInputStream()) {
            String text = new String(read(in)).trim();
            return text.startsWith("Success") ? "Success" : "refused";
        } finally { p.destroy(); }
    }

    /** Android reads this file when it compiles apps on a charging phone. */
    private static String leaveList(Context c) throws IOException {
        byte[] list = list(new File(c.getApplicationInfo().sourceDir));
        if (list == null) return "no list";
        File profile = new File("/data/misc/profiles/cur/" + android.os.Process.myUid() / 100000 + "/"
                + c.getPackageName() + "/primary.prof");
        try (var zip = new ZipInputStream(new java.io.ByteArrayInputStream(list))) {
            if (zip.getNextEntry() == null) return "no list";
            byte[] data = read(zip);
            if (profile.length() >= data.length) return "Android has its own list";
            try (var out = new FileOutputStream(profile)) { out.write(data); }
        }
        return "list saved for the next charge";
    }

    /** The list inside a Muse package, or null when it has none or this Android version cannot use it. */
    static byte[] list(File apk) {
        if (Build.VERSION.SDK_INT < 31) return null;
        try (ZipFile zip = new ZipFile(apk)) {
            var entry = zip.getEntry("assets/base.dm");
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry)) { return read(in); }
        } catch (IOException | RuntimeException e) { return null; }
    }

    private static byte[] read(InputStream in) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
