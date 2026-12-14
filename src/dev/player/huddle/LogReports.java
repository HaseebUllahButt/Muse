package dev.player.huddle;

import android.app.Activity;
import android.content.*;
import android.widget.Toast;
import dev.player.huddle.core.Diag;
import dev.player.huddle.core.LogExchange;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.JSONObject;

public final class LogReports {
    private static final int CAP = 2 * 1024 * 1024;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static boolean busy;

    public static void send(Activity screen) {
        if (busy) {
            Toast.makeText(screen, "Already sending logs", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        MuseApp app = (MuseApp) screen.getApplication();
        Context context = screen.getApplicationContext();
        // One tap, no dialogs: the logs go up in the background and a short note says how it went.
        Toast.makeText(context, "Sending logs", Toast.LENGTH_SHORT).show();
        Huddle.collectLogs().thenAcceptAsync(report -> {
            String code = null;
            try { code = upload(bundle(app, report)); }
            catch (Exception e) { Diag.log("logs", "manual failed " + e.getClass().getSimpleName()); }
            String answer = code;
            String count = report.expected == 0 ? "" : " from " + (1 + report.phones.size()) + " phones";
            Diag.log("logs", "manual " + (answer == null ? "failed" : "sent " + answer + count));
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                busy = false;
                Toast.makeText(context, answer == null ? "Could not send logs. Check the internet."
                        : "Logs sent" + count, Toast.LENGTH_SHORT).show();
            });
        }, worker);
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
