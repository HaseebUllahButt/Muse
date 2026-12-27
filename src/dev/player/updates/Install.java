package dev.player.updates;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;

import dev.player.Prefs;
import dev.player.huddle.Huddle;
import dev.player.huddle.core.Diag;
import dev.player.playback.Player;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Install Muse itself. Android decides whether a confirmation is required. */
public final class Install extends BroadcastReceiver {
    static final int ID = 35421;
    private static final String MANUAL = "update_needs_confirmation", PLAIN = "update_without_speed_list";

    static boolean needsConfirmation(Context c, String tag) {
        return tag.equals(Prefs.get(c).getString(MANUAL, ""));
    }

    static boolean enabled(Context c, String tag) {
        return Build.VERSION.SDK_INT >= 31 && Updates.automatic(c)
                && Prefs.bool(c, Updates.INSTALL, false) && c.getPackageManager().canRequestPackageInstalls()
                && !needsConfirmation(c, tag);
    }

    static void schedule(Context c, String tag) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (Release.code(tag) <= Updates.installed(c) || !enabled(c, tag) || !UpdateFile.file(c, tag).isFile()) {
            jobs.cancel(ID);
        } else if (jobs.getPendingJob(ID) == null) {
            jobs.schedule(new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class))
                    .setRequiresDeviceIdle(true).setRequiresStorageNotLow(true).setPersisted(true).build());
        }
    }

    static boolean inFront() {
        ActivityManager.RunningAppProcessInfo state = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(state);
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    // The player and Huddle keep their state on the main thread. Check before and after copying.
    static boolean idle(Context c) {
        if (c.getSystemService(android.os.PowerManager.class).isInteractive()) return false;
        FutureTask<Boolean> check = new FutureTask<>(() -> !Player.playbackActive() && !Huddle.active());
        new android.os.Handler(android.os.Looper.getMainLooper()).post(check);
        try { return check.get(2, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        catch (Exception e) { return false; }
    }

    static boolean submit(Context c, String tag, File apk, boolean automatic, BooleanSupplier active) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        var params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        byte[] speed = Prefs.bool(c, PLAIN, false) ? null : FullSpeed.list(apk);
        params.setSize(apk.length() + (speed == null ? 0 : speed.length));
        if (Build.VERSION.SDK_INT >= 31)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        boolean submitted = false;
        try (var session = installer.openSession(id)) {
            try (FileInputStream in = new FileInputStream(apk);
                    var out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
                session.fsync(out);
            }
            if (speed != null) try (var out = session.openWrite("base.dm", 0, speed.length)) {
                out.write(speed);
                session.fsync(out);
            }
            if (!active.getAsBoolean()) return false;
            Intent result = new Intent(c, Install.class).putExtra("tag", tag).putExtra("automatic", automatic);
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            session.commit(PendingIntent.getBroadcast(c, id, result, flags).getIntentSender());
            submitted = true;
            Diag.log("update", automatic ? "submitted while idle" : "submitted from update button");
            return true;
        } finally {
            if (!submitted) installer.abandonSession(id);
        }
    }

    @Override public void onReceive(Context c, Intent result) {
        String tag = result.getStringExtra("tag");
        if (Release.code(tag) == 0) return;
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Diag.log("update", "install status " + status);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            UpdateFile.file(c, tag).delete();
            return;
        }
        boolean automatic = result.getBooleanExtra("automatic", false);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = result.getParcelableExtra(Intent.EXTRA_INTENT);
            if (!automatic && inFront() && confirm != null) {
                try {
                    c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                } catch (RuntimeException ignored) { }
            }
            int id = result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            try { c.getPackageManager().getPackageInstaller().abandonSession(id); }
            catch (RuntimeException ignored) { }
        } else if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            // This phone may refuse the speed list. The next try sends only the app.
            Prefs.get(c).edit().putBoolean(PLAIN, true).apply();
        }
        Prefs.get(c).edit().putString(MANUAL, tag).apply();
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED && !automatic) return;
        if (!automatic && inFront())
            Toast.makeText(c, "Could not install. Try again in Settings under Updates.", Toast.LENGTH_LONG).show();
        if (Prefs.bool(c, Updates.AUTO, true)) Updates.notifyUpdate(c, tag);
    }
}
