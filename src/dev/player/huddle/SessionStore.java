package dev.player.huddle;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AtomicFile;

import dev.player.huddle.core.Diag;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.Executor;

/** Short-lived room details for a system restart. Never include them in backups or logs. */
final class SessionStore {
    private final AtomicFile file;
    private final int boot;
    private final Executor disk = Executors.newSingleThreadExecutor();
    private Properties previous;
    private boolean checked;

    SessionStore(Context app) {
        file = new AtomicFile(new File(app.getNoBackupFilesDir(), "active-huddle"));
        int count;
        try { count = Settings.Global.getInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (SecurityException ignored) { count = -1; }
        boot = count;
    }

    void clear() {
        checked = true;
        previous = null;
        disk.execute(file::delete);
    }

    void save(Properties state, boolean refresh, int position) {
        checked = true;
        if (!refresh && state.equals(previous)) return;
        previous = state;
        long now = SystemClock.elapsedRealtime();
        disk.execute(() -> {
            Properties data = new Properties();
            data.putAll(state);
            data.setProperty("boot", Integer.toString(boot));
            data.setProperty("time", Long.toString(now));
            data.setProperty("position", Integer.toString(position));
            FileOutputStream out = null;
            try {
                out = file.startWrite();
                data.store(out, null);
                file.finishWrite(out);
            } catch (IOException e) {
                if (out != null) file.failWrite(out);
                Diag.log("restart", "could not save room");
            }
        });
    }

    // An Android update can close a live guest session without restarting the service.
    private boolean updatedSinceSave(Context app) {
        try {
            long update = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
            return update >= file.getBaseFile().lastModified();
        } catch (android.content.pm.PackageManager.NameNotFoundException e) { return false; }
    }

    Properties read(Context app, boolean serviceRestart) {
        if (checked || !file.getBaseFile().exists()) return null;
        try {
            Properties data = new Properties();
            try (var in = file.openRead()) { data.load(in); }
            if (!serviceRestart && (data.containsKey("hosting") || !updatedSinceSave(app))) {
                if (Build.VERSION.SDK_INT < 30) return null;
                var exits = app.getSystemService(ActivityManager.class)
                        .getHistoricalProcessExitReasons(app.getPackageName(), 0, 1);
                if (exits.isEmpty() || !"OneKeyClean".equals(exits.get(0).getDescription())) return null;
            }
            checked = true;
            long age = SystemClock.elapsedRealtime() - Long.parseLong(data.getProperty("time"));
            if (boot >= 0 && Integer.toString(boot).equals(data.getProperty("boot"))
                    && age >= 0 && age < 90000 && !data.getProperty("room", "").isEmpty()) return data;
            clear();
        } catch (IOException | RuntimeException e) {
            Diag.log("restart", "room unavailable");
        }
        return null;
    }
}
