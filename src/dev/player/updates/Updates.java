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
import android.net.Network;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.provider.Settings;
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
import java.io.File;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Updates {
    public static final String AUTO = "automatic_updates";
    public static final String DOWNLOAD = "download_updates_wifi";
    public static final String INSTALL = "idle_updates";
    private static final String PENDING = "update_permission_tag";
    private static final int PERMISSION = 35422;
    static final int DOWNLOAD_ID = 35420;
    private static final String CHECKED = "release_checked", LATEST = "release_tag", SEEN = "release_seen";
    private static final String CHANNEL = "muse_updates";
    private static final int ID = 35418;
    private static final long INTERVAL = 6 * 3600000L;
    private static final String STAGED = "staged_release", DIGEST = "release_digest", URGENT = "urgent_release";
    private static final String BUCKET = "release_bucket";
    private static final String ASKED = "asked_idle_updates";

    static String digest(Context c, String tag) {
        SharedPreferences p = Prefs.get(c);
        return tag.equals(p.getString("digest_tag", "")) ? p.getString(DIGEST, "") : "";
    }

    static boolean staged(Context c, String tag) {
        return tag.equals(Prefs.get(c).getString(STAGED, ""));
    }

    private static boolean urgent(Context c, String tag) {
        return tag.equals(Prefs.get(c).getString(URGENT, ""));
    }

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    static int installed(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
    }

    // Read GitHub's release list so a preview can reach a fixed group before general release.
    // Only an explicit rollout marker can opt a preview in. Always build the download URL locally.
    private static String fetch(Context c) throws Exception {
        SharedPreferences p = Prefs.get(c);
        int bucket = p.getInt(BUCKET, -1);
        if (bucket < 0) {
            bucket = new java.security.SecureRandom().nextInt(100);
            p.edit().putInt(BUCKET, bucket).apply();
        }
        try {
            JSONArray releases = new JSONArray(fetchMetadata("https://api.github.com/repos/" + Release.REPO
                    + "/releases?per_page=10"));
            String selected = "", digest = "", staged = "";
            boolean urgent = false;
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.getJSONObject(i);
                String tag = release.optString("tag_name"), notes = release.optString("body");
                if (release.optBoolean("draft", true) || Release.code(tag) <= Release.code(selected)) continue;
                boolean preview = release.optBoolean("prerelease", true);
                int percent = preview ? Release.rollout(notes) : 100;
                if (preview && percent == 0) {
                    if (Release.code(tag) > Release.code(staged)) staged = tag;
                    continue;
                }
                JSONArray assets = release.getJSONArray("assets");
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject a = assets.getJSONObject(j);
                    if (!Release.APK.equals(a.optString("name")) || !"uploaded".equals(a.optString("state"))
                            || a.optLong("size") <= 0 || !Release.download(tag).equals(a.optString("browser_download_url")))
                        continue;
                    boolean priority = !preview && notes.contains("<!-- muse-urgent -->");
                    if (preview && Release.code(tag) > Release.code(staged)) staged = tag;
                    if (!Release.eligible(bucket, percent, priority)) break;
                    selected = tag;
                    urgent = priority;
                    String hash = a.optString("digest");
                    digest = hash.matches("sha256:[a-f0-9]{64}") ? hash.substring(7) : "";
                    break;
                }
            }
            if (selected.isEmpty()) throw new IOException("No stable release");
            p.edit().putString(STAGED, staged).putString(URGENT, urgent ? selected : "")
                    .putString("digest_tag", selected).putString(DIGEST, digest).apply();
            return selected;
        } catch (Exception e) {
            // GitHub API limits apply to everyone sharing an IP address.
            Diag.log("update", "checking GitHub download page");
            return checkDownload();
        }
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

    private static String fetchMetadata(String url) throws IOException {
        HttpURLConnection c = connect(url);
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
            jobs.cancel(Install.ID);
            jobs.cancel(DOWNLOAD_ID);
            c.getSystemService(NotificationManager.class).cancel(ID);
            return;
        }
        scheduleDownload(c, Prefs.get(c).getString(LATEST, ""));
        JobInfo check = jobs.getPendingJob(ID);
        if (check == null || check.getIntervalMillis() != INTERVAL)
            jobs.schedule(new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(INTERVAL).setPersisted(true).build());
    }

    static boolean automatic(Context c) {
        return !TestMode.allowed(c) && Prefs.bool(c, AUTO, true) && Prefs.bool(c, DOWNLOAD, true);
    }

    private static boolean ready(Context c, String tag) {
        return UpdateFile.file(c, tag).isFile();
    }

    static String cached(Context c) {
        String tag = Prefs.get(c).getString(LATEST, "");
        return Release.code(tag) > installed(c) && ready(c, tag) ? tag : null;
    }

    // Serialize with web downloads. Never store a version seen only in an untrusted offer.
    static void receive(Context c, String tag, java.util.function.Predicate<File> fetch, Runnable finished) {
        worker.execute(() -> {
            File temp = new File(c.getCacheDir(), "nearby-update.apk");
            try {
                if (!automatic(c) || Release.code(tag) <= installed(c) || staged(c, tag)
                        || Release.code(tag) <= Release.code(cached(c))) return;
                if (!fetch.test(temp) || !automatic(c) || !UpdateFile.verified(c, temp, tag)) return;
                String digest = digest(c, tag);
                if (!digest.isEmpty() && !digest.equals(UpdateFile.sha256(temp))) return;
                File dest = UpdateFile.file(c, tag);
                File dir = dest.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs() || !temp.renameTo(dest)) return;
                Prefs.get(c).edit().putString(LATEST, tag).apply();
                UpdateFile.clean(c, tag);
                Diag.log("update", "verified nearby " + tag);
                main.post(() -> {
                    scheduleDownload(c, tag);
                    if (automatic(c) && !Install.enabled(c, tag) && !seen(c, tag)) notifyUpdate(c, tag);
                });
            } catch (Exception e) {
                Diag.log("update", "nearby failed " + e.getClass().getSimpleName());
            } finally {
                temp.delete();
                finished.run();
            }
        });
    }

    private static void scheduleDownload(Context c, String tag) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        Install.schedule(c, tag);
        if (!automatic(c) || Release.code(tag) <= installed(c) || ready(c, tag)) {
            jobs.cancel(DOWNLOAD_ID);
            return;
        }
        if (jobs.getPendingJob(DOWNLOAD_ID) != null) return;
        NetworkRequest wifi = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build();
        var job = new JobInfo.Builder(DOWNLOAD_ID, new ComponentName(c, UpdateJob.class));
        if (Build.VERSION.SDK_INT >= 28) job.setRequiredNetwork(wifi);
        else job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED);
        jobs.schedule(job.setRequiresStorageNotLow(true).setPersisted(true).build());
    }

    static void download(Context c, Network jobNetwork, BooleanSupplier running, Consumer<Boolean> done) {
        worker.execute(() -> {
            String tag = Prefs.get(c).getString(LATEST, "");
            BooleanSupplier active = () -> running.getAsBoolean() && automatic(c)
                    && tag.equals(Prefs.get(c).getString(LATEST, ""));
            boolean retry = false;
            try {
                if (!active.getAsBoolean() || Release.code(tag) <= installed(c)) return;
                ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
                Network wifi = Build.VERSION.SDK_INT < 28 ? cm.getActiveNetwork() : jobNetwork;
                NetworkCapabilities caps = wifi == null ? null : cm.getNetworkCapabilities(wifi);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                    throw new IOException("Waiting for Wi-Fi");
                Diag.log("update", "downloading on Wi-Fi");
                UpdateFile.obtain(c, tag, wifi, active);
                Diag.log("update", "download ready");
                main.post(() -> {
                    if (!active.getAsBoolean()) return;
                    Install.schedule(c, tag);
                    if (!Install.enabled(c, tag) && !seen(c, tag)) notifyUpdate(c, tag);
                });
            } catch (Exception e) {
                Diag.log("update", "download failed " + e.getClass().getSimpleName());
                retry = active.getAsBoolean();
            } finally {
                boolean reschedule = retry;
                main.post(() -> done.accept(reschedule));
            }
        });
    }

    static void installIdle(Context c, BooleanSupplier running, Consumer<Boolean> done) {
        worker.execute(() -> {
            String tag = Prefs.get(c).getString(LATEST, "");
            BooleanSupplier active = () -> running.getAsBoolean() && Install.enabled(c, tag)
                    && tag.equals(Prefs.get(c).getString(LATEST, ""));
            boolean retry = false;
            try {
                if (!active.getAsBoolean() || !ready(c, tag) || Release.code(tag) <= installed(c)) return;
                if (!Install.idle(c)) { retry = true; return; }
                File file = UpdateFile.file(c, tag);
                if (!UpdateFile.verified(c, file, tag)) {
                    file.delete();
                    main.post(() -> scheduleDownload(c, tag));
                    return;
                }
                retry = !Install.submit(c, tag, file, true, () -> active.getAsBoolean() && Install.idle(c));
            } catch (Exception e) {
                Diag.log("update", "idle install failed " + e.getClass().getSimpleName());
                if (active.getAsBoolean()) main.post(() -> notifyUpdate(c, tag));
            } finally {
                boolean reschedule = retry;
                main.post(() -> done.accept(reschedule));
            }
        });
    }

    private static boolean seen(Context c, String tag) {
        String last = Prefs.get(c).getString(SEEN, "");
        return last.equals(tag + "-ready") || last.equals(tag);
    }

    public static void opened(Activity a) {
        // Some phones recreate Muse while the system permission page is open.
        if (Prefs.get(a).contains(PENDING)) permissionResult(a, PERMISSION);
        if (Prefs.bool(a, INSTALL, false) && !a.getPackageManager().canRequestPackageInstalls())
            Prefs.get(a).edit().putBoolean(INSTALL, false).apply();
        schedule(a);
        if (TestMode.allowed(a) || !Prefs.bool(a, AUTO, true)) return;
        String tag = Prefs.get(a).getString(LATEST, "");
        boolean tapped = CHANNEL.equals(a.getIntent().getAction());
        if (tapped) a.getIntent().setAction(null);
        if (Release.code(tag) <= installed(a)) {
            a.getSystemService(NotificationManager.class).cancel(ID);
            if (!tag.isEmpty() && ready(a, tag)) worker.execute(() -> UpdateFile.clean(a.getApplicationContext(), ""));
        } else if (tapped || (!Install.enabled(a, tag) && !seen(a, tag))) show(a, tag);
        if (Release.code(tag) <= installed(a)) offerSetup(a);
        check(a.getApplicationContext(), null, null);
    }

    public static void offerSetup(Activity a) {
        SharedPreferences p = Prefs.get(a);
        if (Build.VERSION.SDK_INT < 31 || !automatic(a) || p.contains(INSTALL) || p.getBoolean(ASKED, false)
                || !dev.player.library.Library.hasPermission(a)
                || (!p.getBoolean("folder_step_skipped", false)
                && p.getStringSet(Prefs.MUSIC_FOLDERS, java.util.Collections.emptySet()).isEmpty())
                || dev.player.huddle.Huddle.active() || dev.player.playback.Player.playbackActive()
                || a.isFinishing() || a.isDestroyed()) return;
        p.edit().putBoolean(ASKED, true).apply();
        new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Keep Muse up to date?")
                .setMessage("Get signed updates over Wi-Fi or from nearby Huddle phones. Muse waits until music and Huddle stop and your phone is idle."
                        + (a.getPackageManager().canRequestPackageInstalls() ? "" :
                           "\n\nAllow installs from Muse on the next screen, then return here."))
                .setPositiveButton("Enable", (d,w) -> queue(a))
                .setNegativeButton("Not now", (d,w) -> p.edit().putBoolean(INSTALL, false).apply()).show();
    }

    public static void manual(Activity a) {
        String cached = Prefs.get(a).getString(LATEST, "");
        if (Release.code(cached) > installed(a) && ready(a, cached)) {
            show(a, cached);
            return;
        }
        Toast.makeText(a, "Checking for updates…", Toast.LENGTH_SHORT).show();
        check(a.getApplicationContext(), a, null);
    }

    static void check(Context c, Activity manual, Runnable done) {
        worker.execute(() -> {
            SharedPreferences prefs = Prefs.get(c);
            try {
                long elapsed = System.currentTimeMillis() - prefs.getLong(CHECKED, 0);
                if (manual == null && (!prefs.getBoolean(AUTO, true) || (elapsed >= 0 && elapsed < INTERVAL / 2))) return;
                Diag.log("update", manual == null ? "scheduled check" : "manual check");
                String fetched = fetch(c), local = cached(c);
                String tag = Release.code(local) > Release.code(fetched) && !staged(c, local) ? local : fetched;
                boolean newer = Release.code(tag) > installed(c);
                Diag.log("update", newer ? "available" : "current");
                prefs.edit().putLong(CHECKED, System.currentTimeMillis()).putString(LATEST, tag).apply();
                main.post(() -> {
                    scheduleDownload(c, tag);
                    if (manual != null && !manual.isFinishing() && !manual.isDestroyed()) {
                        if (newer) show(manual, tag);
                        else Toast.makeText(c, "Muse is up to date", Toast.LENGTH_LONG).show();
                    } else if (newer && prefs.getBoolean(AUTO, true)
                            && (!Install.enabled(c, tag) || urgent(c, tag)) && !seen(c, tag)) {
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

    static void notifyUpdate(Context c, String tag) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Muse updates", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(c, ID, new Intent(c, MainActivity.class).setAction(CHANNEL),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(ID, new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setOnlyAlertOnce(true)
                .setContentTitle((urgent(c, tag) ? "Important update for Muse " : "Muse ") + tag.substring(1) + " is available")
                .setContentText(ready(c, tag) ? "Downloaded. Tap to update Muse." : "Tap to review the update.")
                .setAutoCancel(true).setContentIntent(open).build());
    }

    private static void show(Activity a, String tag) {
        boolean downloaded = ready(a, tag);
        SharedPreferences prefs = Prefs.get(a);
        prefs.edit().putString(SEEN, tag).apply();
        a.getSystemService(NotificationManager.class).cancel(ID);
        boolean permission = !TestMode.allowed(a) && !a.getPackageManager().canRequestPackageInstalls();
        boolean canQueue = Build.VERSION.SDK_INT >= 31 && automatic(a) && !Install.needsConfirmation(a, tag);
        boolean enabled = Install.enabled(a, tag);
        String message = downloaded ? "Your update is ready." : "Muse will download and verify the update.";
        if (canQueue) message += "\n\nMuse can download over Wi-Fi and update when your phone is idle. Music and Huddle keep playing.";
        if (permission) message += "\n\nAllow installs from Muse in Android settings, then return here.";
        var dialog = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Muse " + tag.substring(1) + " is available")
                .setMessage(message)
                .setPositiveButton("Update now", (d, w) -> install(a, tag))
                .setNeutralButton("What’s new", (d, w) -> open(a, Release.SITE + "/tag/" + tag))
                .setNegativeButton("Later", null);
        if (canQueue && enabled) {
            dialog.setNegativeButton("When idle", (d, w) -> queue(a));
        } else if (canQueue) {
            android.widget.CheckBox auto = new android.widget.CheckBox(a);
            auto.setText("Install this and future updates when idle");
            auto.setChecked(prefs.getBoolean(INSTALL, true));
            dialog.setView(auto);
            AlertDialog prompt = dialog.setPositiveButton(auto.isChecked() ? "When idle" : "Update now", (d, w) -> {
                if (auto.isChecked()) queue(a);
                else {
                    prefs.edit().putBoolean(INSTALL, false).apply();
                    install(a, tag);
                }
            }).show();
            auto.setOnCheckedChangeListener((v, checked) ->
                    prompt.getButton(AlertDialog.BUTTON_POSITIVE).setText(checked ? "When idle" : "Update now"));
            return;
        }
        dialog.show();
    }

    public static void queue(Activity a) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            requestPermission(a, "");
            return;
        }
        Prefs.get(a).edit().putBoolean(INSTALL, true).apply();
        schedule(a);
        a.getSystemService(NotificationManager.class).cancel(ID);
        Toast.makeText(a, "Muse will update when music and Huddle stop and your phone is idle.", Toast.LENGTH_LONG).show();
    }

    public static void requestPermission(Activity a, String tag) {
        Prefs.get(a).edit().putString(PENDING, tag).apply();
        try {
            a.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName())), PERMISSION);
        } catch (android.content.ActivityNotFoundException e) {
            Prefs.get(a).edit().remove(PENDING).putBoolean(INSTALL, false).apply();
            Toast.makeText(a, "Open Android settings and allow installs from Muse.", Toast.LENGTH_LONG).show();
        }
    }

    public static boolean permissionResult(Activity a, int code) {
        if (code != PERMISSION) return false;
        SharedPreferences prefs = Prefs.get(a);
        if (!prefs.contains(PENDING)) return true;
        String tag = prefs.getString(PENDING, "");
        prefs.edit().remove(PENDING).apply();
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            prefs.edit().putBoolean(INSTALL, false).apply();
            Toast.makeText(a, "Update paused. Try again in Settings under Updates.", Toast.LENGTH_LONG).show();
        } else if (tag.isEmpty()) queue(a);
        else if (Release.code(tag) > installed(a)) install(a, tag);
        return true;
    }

    private static void install(Activity a, String tag) {
        if (TestMode.allowed(a)) { open(a, Release.download(tag)); return; }
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            requestPermission(a, tag);
            return;
        }
        Context c = a.getApplicationContext();
        boolean cached = ready(c, tag);
        AlertDialog progress = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(cached ? "Updating Muse…" : "Downloading Muse…")
                .setMessage("Muse will close when Android installs the update.")
                .setNegativeButton("Later", null).show();
        java.util.concurrent.atomic.AtomicBoolean proceed = new java.util.concurrent.atomic.AtomicBoolean(true);
        progress.setOnDismissListener(d -> proceed.set(false));
        Prefs.get(c).edit().putString(SEEN, tag + "-ready").apply();
        worker.execute(() -> {
            boolean submitted = false;
            try {
                File file = UpdateFile.obtain(c, tag, null, () -> true);
                submitted = Install.submit(c, tag, file, false, () -> proceed.get() && Install.inFront());
            } catch (Exception e) {
                Diag.log("update", "manual update failed " + e.getClass().getSimpleName());
            }
            boolean ok = submitted;
            main.post(() -> {
                if (a.isFinishing() || a.isDestroyed() || !progress.isShowing()) return;
                progress.dismiss();
                if (ok || !Install.inFront()) return;
                new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Could not open the update")
                        .setMessage("Check your connection and free space, then try again.")
                        .setPositiveButton("Retry", (d, w) -> install(a, tag))
                        .setNegativeButton("Later", null).show();
            });
        });
    }

    private static void open(Activity a, String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(a, "Open GitHub in a browser to download Muse.", Toast.LENGTH_LONG).show();
        }
    }
}
