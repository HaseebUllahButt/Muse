package dev.player.updates;

import dev.player.huddle.core.Diag;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import dev.player.MainActivity;
import dev.player.Prefs;
import dev.player.TestMode;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Updates {
    public static final String AUTO = "automatic_updates";
    private static final String CHECKED = "release_checked", LATEST = "release_tag", SEEN = "release_seen";
    private static final String CHANNEL = "muse_updates";
    private static final int ID = 35418;
    private static final long DAY = 86400000L;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static int installed(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
    }

    // Accept only a complete APK from the chosen stable release. Build the link locally.
    static String latest(String json) throws Exception {
        JSONObject release = new JSONObject(json);
        String tag = release.getString("tag_name");
        if (release.getBoolean("draft") || release.getBoolean("prerelease") || Release.code(tag) == 0)
            throw new IOException("No stable release");
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (Release.APK.equals(a.optString("name")) && "uploaded".equals(a.optString("state"))
                    && a.optLong("size") > 0 && Release.download(tag).equals(a.optString("browser_download_url")))
                return tag;
        }
        throw new IOException("Release has no APK");
    }

    private static String fetch() throws Exception {
        String json;
        try {
            json = fetchMetadata();
        } catch (IOException e) {
            // GitHub limits API requests by public IP. Other users can exhaust that limit.
            android.util.Log.i("MuseUpdates", "Trying the release download page", e);
            return checkDownload();
        }
        return latest(json);
    }

    private static HttpURLConnection connect(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(7000);
        c.setReadTimeout(9000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "Muse-Android");
        return c;
    }

    private static String fetchMetadata() throws IOException {
        HttpURLConnection c = connect("https://api.github.com/repos/" + Release.REPO + "/releases/latest");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("GitHub API returned HTTP " + status);
            try (var in = c.getInputStream(); var bytes = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) != -1;) {
                    if (bytes.size() + n > 1048576) throw new IOException("Release too large");
                    bytes.write(buf, 0, n);
                }
                return bytes.toString(StandardCharsets.UTF_8.name());
            }
        } finally { c.disconnect(); }
    }

    /** Read headers only. The latest link can redirect even when the release has no APK. */
    private static String checkDownload() throws IOException {
        HttpURLConnection link = connect(Release.SITE + "/latest/download/" + Release.APK);
        String tag;
        try {
            link.setRequestMethod("HEAD");
            if (link.getResponseCode() != HttpURLConnection.HTTP_MOVED_TEMP)
                throw new IOException("No latest download");
            tag = Release.tagFromDownload(link.getHeaderField("Location"));
            if (tag == null) throw new IOException("Invalid release link");
        } finally { link.disconnect(); }

        HttpURLConnection apk = connect(Release.download(tag));
        try {
            apk.setRequestMethod("HEAD");
            apk.setInstanceFollowRedirects(true);
            if (apk.getResponseCode() != 200 || apk.getContentLengthLong() <= 0
                    || !"application/vnd.android.package-archive".equals(apk.getContentType()))
                throw new IOException("No complete Muse APK");
            return tag;
        } finally { apk.disconnect(); }
    }

    public static void schedule(Context c) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!Prefs.bool(c, AUTO, true) || TestMode.allowed(c)) {
            jobs.cancel(ID);
            c.getSystemService(NotificationManager.class).cancel(ID);
            return;
        }
        if (jobs.getPendingJob(ID) == null)
            jobs.schedule(new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(DAY).setPersisted(true).build());
    }

    public static void opened(Activity a) {
        schedule(a);
        if (TestMode.allowed(a) || !Prefs.bool(a, AUTO, true)) return;
        String tag = Prefs.get(a).getString(LATEST, "");
        if (Release.code(tag) <= installed(a)) a.getSystemService(NotificationManager.class).cancel(ID);
        else if (!tag.equals(Prefs.get(a).getString(SEEN, ""))) show(a, tag);
        check(a.getApplicationContext(), null, null);
    }

    public static void manual(Activity a) {
        Toast.makeText(a, "Checking GitHub for updates…", Toast.LENGTH_SHORT).show();
        check(a.getApplicationContext(), a, null);
    }

    static void check(Context c, Activity manual, Runnable done) {
        worker.execute(() -> {
            SharedPreferences prefs = Prefs.get(c);
            try {
                long elapsed = System.currentTimeMillis() - prefs.getLong(CHECKED, 0);
                if (manual == null && (!prefs.getBoolean(AUTO, true) || (elapsed >= 0 && elapsed < DAY / 2))) return;
                Diag.log("update", manual == null ? "scheduled check" : "manual check");
                String tag = fetch();
                boolean newer = Release.code(tag) > installed(c);
                Diag.log("update", newer ? "available" : "current");
                prefs.edit().putLong(CHECKED, System.currentTimeMillis()).putString(LATEST, tag).apply();
                main.post(() -> {
                    if (manual != null && !manual.isFinishing() && !manual.isDestroyed()) {
                        if (newer) show(manual, tag);
                        else Toast.makeText(c, "Muse is up to date", Toast.LENGTH_LONG).show();
                    } else if (newer && prefs.getBoolean(AUTO, true) && !tag.equals(prefs.getString(SEEN, ""))) {
                        notifyUpdate(c, tag);
                    }
                });
            } catch (Exception e) {
                Diag.log("update", "failed " + e.getClass().getSimpleName());
                if (manual != null) main.post(() -> {
                    if (manual.isFinishing() || manual.isDestroyed()) return;
                    new AlertDialog.Builder(manual, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Could not check for updates")
                            .setMessage("Check your connection or open the latest Muse release in your browser.")
                            .setPositiveButton("Open GitHub", (d, w) -> open(manual, Release.SITE + "/latest"))
                            .setNegativeButton("Cancel", null).show();
                });
            } finally {
                if (done != null) main.post(done);
            }
        });
    }

    private static void notifyUpdate(Context c, String tag) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Muse updates", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(c, ID, new Intent(c, MainActivity.class).setAction(CHANNEL),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(ID, new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setOnlyAlertOnce(true)
                .setContentTitle("Muse " + tag.substring(1) + " is available")
                .setContentText("Tap to review the update from GitHub.")
                .setAutoCancel(true).setContentIntent(open).build());
    }

    private static void show(Activity a, String tag) {
        Prefs.get(a).edit().putString(SEEN, tag).apply();
        a.getSystemService(NotificationManager.class).cancel(ID);
        new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Muse " + tag.substring(1) + " is available")
                .setMessage("Download Muse.apk from GitHub. Open the file and tap Update. Your music and settings stay on this phone.")
                .setPositiveButton("Download", (d, w) -> open(a, Release.download(tag)))
                .setNeutralButton("What’s new", (d, w) -> open(a, Release.SITE + "/tag/" + tag))
                .setNegativeButton("Later", null).show();
    }

    private static void open(Activity a, String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(a, "Open GitHub in a browser to download Muse.", Toast.LENGTH_LONG).show();
        }
    }
}
