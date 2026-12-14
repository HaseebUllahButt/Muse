package dev.player.huddle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.widget.Toast;
import dev.player.huddle.core.Diag;
import dev.player.huddle.core.LogExchange;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.JSONObject;

public final class LogReports {
    private static final int CAP = 2 * 1024 * 1024;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static boolean busy;

    public static void send(Activity screen) {
        if (busy) {
            Toast.makeText(screen, "Already collecting logs", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        MuseApp app = (MuseApp) screen.getApplication();
        AlertDialog progress = new AlertDialog.Builder(screen).setTitle("Send logs")
                .setMessage("Collecting logs from this phone and connected Huddle phones…")
                .setNegativeButton("Hide", null).show();
        Huddle.collectLogs().thenAcceptAsync(report -> {
            File file = null;
            String code = null;
            try {
                byte[] bytes = bundle(app, report);
                File dir = new File(app.getCacheDir(), "reports");
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old)
                    if (System.currentTimeMillis() - f.lastModified() > 86400000) f.delete();
                File saved = new File(dir, UUID.randomUUID() + ".zip");
                Files.write(saved.toPath(), bytes);
                file = saved;
                code = upload(bytes);
            } catch (Exception e) { Diag.log("logs", "manual failed " + e.getClass().getSimpleName()); }
            File share = file;
            String answer = code;
            screen.runOnUiThread(() -> {
                busy = false;
                if (screen.isFinishing() || screen.isDestroyed()) return;
                progress.dismiss();
                String count = report.expected == 0 ? "This phone only" :
                        (1 + report.phones.size()) + " of " + (1 + report.expected) + " phones";
                AlertDialog.Builder result = new AlertDialog.Builder(screen).setNegativeButton("Close", null);
                if (share == null) result.setTitle("Could not collect logs");
                else {
                    result.setNeutralButton("Share", (d, w) -> share(screen, share));
                    if (answer == null) result.setTitle("Upload failed").setMessage(count + ". Share the file instead.");
                    else result.setTitle("Logs sent").setMessage(answer + "\n\n" + count + ". Expires in 14 days.")
                            .setPositiveButton("Copy", (d, w) -> screen.getSystemService(ClipboardManager.class)
                                    .setPrimaryClip(ClipData.newPlainText("Muse logs", answer)));
                }
                result.show();
            });
        }, worker);
    }

    private static void share(Activity screen, File file) {
        Uri uri = Uri.parse("content://" + screen.getPackageName() + ".logs/" + file.getName());
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        screen.startActivity(Intent.createChooser(send, "Share Muse logs"));
    }

    static byte[] bundle(MuseApp app, LogExchange.Report report) throws Exception {
        byte[] local = app.read(false);
        int n = local.length;
        while (true) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
                zip.putNextEntry(new ZipEntry("this-phone.log"));
                zip.write(local, local.length - n, n);
                int i = 0;
                // Keep peer data opaque. A damaged or hostile gzip cannot expand on this phone.
                for (byte[] peer : report.phones) {
                    zip.putNextEntry(new ZipEntry("phone-" + (++i) + ".log.gz"));
                    zip.write(peer);
                }
            }
            if (buffer.size() <= CAP) return buffer.toByteArray();
            if (n == 0) throw new IOException("Report too large");
            n /= 2;
        }
    }

    static String upload(byte[] bytes) throws Exception {
        if (bytes.length > CAP) throw new IOException();
        HttpURLConnection c = (HttpURLConnection) new URL(RemoteInvite.SITE + "/logs").openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/zip");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            if (c.getResponseCode() != 200) {
                Diag.log("logs", "HTTP " + c.getResponseCode());
                throw new IOException();
            }
            try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                String code = new JSONObject(in.readLine()).getString("code");
                if (!code.matches("[A-F0-9]{10}")) throw new IOException();
                Diag.log("logs", "sent " + bytes.length + " bytes");
                return code;
            }
        } finally { c.disconnect(); }
    }
}
