package dev.player.huddle;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;
import dev.player.huddle.core.Diag;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Only the log thread touches the files. */
public final class MuseApp extends Application implements Diag.Sink {
    private static final int LIMIT = 1024 * 1024;
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:bearer|token|key|secret|pass(?:word)?|ticket|resume|tok|htok)[\\s=:]+[^\\s,]+|[A-Za-z0-9_+/=-]{32,}");
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "muse-log"));
    private final SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US);
    private File current, old;
    private long sessionBytes;
    private String header;

    @Override public void onCreate() {
        super.onCreate();
        writer.execute(this::start);
        Diag.setSink(this);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                writer.submit(() -> crash(thread, error)).get(1500, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
            }
        });
    }

    private void start() {
        current = new File(getNoBackupFilesDir(), "muse.log");
        old = new File(getNoBackupFilesDir(), "previous.log");
        StringBuilder details = new StringBuilder();
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_PERMISSIONS);
            details.append("Muse ").append(p.versionName).append(" Android ").append(Build.VERSION.RELEASE)
                    .append(" ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL);
            for (String name : p.requestedPermissions)
                details.append(" ").append(name.substring(name.lastIndexOf('.') + 1))
                        .append(checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED ? "+" : "-");
            details.append(" allFiles=").append(android.os.Environment.isExternalStorageManager());
        } catch (Exception ignored) { details.append(" permissions unavailable"); }
        header = details + " " + radios();
        append(System.currentTimeMillis(), "start", "muse-log", header);
        try {
            IntentFilter filter = new IntentFilter(LocationManager.MODE_CHANGED_ACTION);
            filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    writer.execute(() -> Diag.log("radios", radios()));
                }
            }, filter);
            getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                private String last = "";
                @Override public void onLost(Network n) { last = ""; Diag.log("network", "lost " + n); }
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                    String state = n + " wifi=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            + " mobile=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                            + " vpn=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                            + " online=" + caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    if (!state.equals(last)) Diag.log("network", state);
                    last = state;
                }
            });
        } catch (RuntimeException e) { Diag.log("network", "monitor unavailable"); }
        LogJob.restore(this);
    }

    private String radios() {
        String location = "unknown", wifi = "unknown", bt = "unknown";
        try { location = "" + getSystemService(LocationManager.class).isLocationEnabled(); } catch (RuntimeException ignored) {}
        try { wifi = "" + getSystemService(WifiManager.class).isWifiEnabled(); } catch (RuntimeException ignored) {}
        try { bt = "" + getSystemService(BluetoothManager.class).getAdapter().isEnabled(); } catch (RuntimeException ignored) {}
        return "Location=" + location + " Wi-Fi=" + wifi + " Bluetooth=" + bt;
    }

    private void crash(Thread thread, Throwable error) {
        try { new File(getNoBackupFilesDir(), "crash").createNewFile(); } catch (IOException ignored) {}
        // Exception messages can include URLs and credentials. Keep types and frames.
        for (int i = 0; i < 12 && error != null; i++, error = error.getCause()) {
            append(System.currentTimeMillis(), "crash", thread.getName(), error.getClass().getName());
            for (StackTraceElement frame : error.getStackTrace())
                append(System.currentTimeMillis(), "crash", thread.getName(), "  at " + frame);
        }
    }

    @Override public void write(long wall, String area, String text) {
        String thread = Thread.currentThread().getName();
        writer.execute(() -> append(wall, area, thread, text));
    }

    private void append(long wall, String area, String thread, String text) {
        try {
            time.setTimeZone(TimeZone.getDefault());
            String line = area + " [" + thread + "] " + text;
            line = SECRET.matcher(line).replaceAll("[redacted]").replace('\n', ' ').replace('\r', ' ');
            if (line.length() > 3000) line = line.substring(0, 3000);
            line = time.format(new Date(wall)) + " " + line;
            Log.i("Muse", line);
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (current.length() + bytes.length > LIMIT && !current.renameTo(old)) return;
            try (OutputStream out = new FileOutputStream(current, true)) { out.write(bytes); }
            sessionBytes += bytes.length;
        } catch (IOException | RuntimeException ignored) {}
    }

    void beginSession() {
        writer.execute(() -> sessionBytes = 0);
        dev.player.huddle.core.LogExchange.source = () -> read(true);
    }

    byte[] read(boolean sessionOnly) throws Exception {
        return writer.submit(() -> {
            int n = (int) Math.min(old.length() + current.length(), sessionOnly ? sessionBytes : 2 * LIMIT);
            int recent = (int) Math.min(n, current.length());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            tail(old, n - recent, out);
            tail(current, recent, out);
            // Keep the model and version even when only a short tail fits.
            out.write((time.format(new Date()) + " report [muse-log] " + header + "\n").getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        }).get(4, TimeUnit.SECONDS);
    }

    private static void tail(File file, int count, OutputStream out) throws IOException {
        if (count == 0) return;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(input.length() - count);
            byte[] block = new byte[32768];
            for (int n; (n = input.read(block)) > 0;) out.write(block, 0, n);
        }
    }
}
