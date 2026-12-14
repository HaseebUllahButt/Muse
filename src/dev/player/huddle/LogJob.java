package dev.player.huddle;

import android.app.job.*;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;
import dev.player.huddle.core.Diag;
import dev.player.huddle.core.LogExchange;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.*;

/** Keep a single pending failure report across network interruptions and restarts. */
public final class LogJob extends JobService {
    private static final int ID = 35419;
    private static final long INTERVAL = 600000;
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private JobParameters active;

    static void restore(MuseApp app) {
        File crash = new File(app.getNoBackupFilesDir(), "crash");
        if (crash.exists()) failed(app, "previous crash");
        else if (pending(app).exists()) schedule(app);
    }

    private static File pending(MuseApp app) { return new File(app.getNoBackupFilesDir(), "pending.zip"); }

    static void failed(MuseApp app, String reason) {
        Diag.log("logs", "automatic report after " + reason);
        io.execute(() -> {
            try {
                File temp = new File(app.getNoBackupFilesDir(), "report.tmp");
                Files.write(temp.toPath(), LogReports.bundle(app, new LogExchange.Report()));
                if (!temp.renameTo(pending(app))) return;
                if ("previous crash".equals(reason)) new File(app.getNoBackupFilesDir(), "crash").delete();
                schedule(app);
            } catch (Exception e) { Diag.log("logs", "failed to save report"); }
        });
    }

    private static void schedule(MuseApp app) {
        try {
            JobScheduler jobs = app.getSystemService(JobScheduler.class);
            if (jobs.getPendingJob(ID) == null)
                jobs.schedule(new JobInfo.Builder(ID, new ComponentName(app, LogJob.class))
                        .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setBackoffCriteria(INTERVAL, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
        } catch (RuntimeException e) { Diag.log("logs", "could not schedule retry"); }
    }

    @Override public boolean onStartJob(JobParameters params) {
        active = params;
        MuseApp app = (MuseApp) getApplication();
        io.execute(() -> {
            File file = pending(app);
            try {
                long age = System.currentTimeMillis() - file.lastModified();
                if (age > 14L * 86400000) file.delete();
                File stamp = new File(app.getNoBackupFilesDir(), "last-send");
                long elapsed = System.currentTimeMillis() - stamp.lastModified();
                if (file.exists() && (elapsed < 0 || elapsed >= INTERVAL)) {
                    stamp.createNewFile();
                    stamp.setLastModified(System.currentTimeMillis());
                    LogReports.upload(Files.readAllBytes(file.toPath()));
                    file.delete();
                }
            } catch (Exception e) { Diag.log("logs", "automatic upload deferred"); }
            boolean retry = file.exists();
            new Handler(Looper.getMainLooper()).post(() -> {
                if (active != params) return;
                active = null;
                jobFinished(params, retry);
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { active = null; return true; }
}
