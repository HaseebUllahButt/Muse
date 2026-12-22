package dev.player.huddle;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import dev.player.R;
import dev.player.playback.Player;

/** Keeps the session alive with the screen off, and keeps Wi-Fi quick (low delay). */
public class HuddleService extends Service implements Huddle.Listener, Player.Listener {
    private static final String CHANNEL = "huddle", ACTION_LEAVE = "dev.player.HUDDLE_LEAVE";
    private static final int ID = 7, ASK_ID = 8;
    private static final String ASK_CHANNEL = "huddle_ask";
    private Huddle huddle;
    private WifiManager.WifiLock wifiLock;
    /** Keeps the phone awake while paused, so it still answers the host's 1 s check and is not dropped. */
    private PowerManager.WakeLock wakeLock;
    private static volatile boolean running;
    private String shown = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = () -> huddle.networkChanged();
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        private boolean initial = true;
        @Override public void onAvailable(Network n) {
            if (!initial) changed();
            initial = false;
        }
        @Override public void onLost(Network n) { initial = false; changed(); }
        private void changed() {
            main.removeCallbacks(refresh);
            main.postDelayed(refresh, 450);
        }
    };

    // Android 12+ refuses this while the app is in the background. Never crash for it.
    static void start(Context c) {
        if (running) return;
        try { c.startForegroundService(new Intent(c, HuddleService.class)); }
        catch (RuntimeException e) { Log.w("Huddle", "cannot start the Huddle service", e); }
    }

    static void stop(Context c) {
        running = false;
        c.stopService(new Intent(c, HuddleService.class));
    }

    /** Tells the host that someone wants to join (shows even when the app is closed). */
    static void ask(Context c, String who) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(ASK_CHANNEL, "Join requests", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(ch);
        PendingIntent open = PendingIntent.getActivity(c, 2, new Intent(c, HuddleActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(ASK_ID, new Notification.Builder(c, ASK_CHANNEL)
                .setSmallIcon(R.drawable.ic_huddle)
                .setContentTitle(who + " wants to join")
                .setContentText("Tap to allow or turn away.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    static void clearAsk(Context c) { c.getSystemService(NotificationManager.class).cancel(ASK_ID); }

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        huddle = Huddle.get(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, Huddle.NAME, NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        showForeground();
        WifiManager wm = getSystemService(WifiManager.class);
        wifiLock = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "huddle");
        wifiLock.setReferenceCounted(false);
        updateWifi();
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muse:huddle");
        wakeLock.setReferenceCounted(false);
        Player.get().addListener(this);
        huddle.addListener(this);
        updateWake();
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network, main);
    }

    private void showForeground() {
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(ID, build());
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && ACTION_LEAVE.equals(i.getAction())) { huddle.leave(); return START_NOT_STICKY; }
        // A start can reach a service that is still closing. Android still expects the notification again.
        try { showForeground(); } catch (RuntimeException e) { Log.w("Huddle", "cannot show the Huddle notice", e); }
        if (i == null) huddle.restoreRoom(true);
        if (huddle.role() == Huddle.IDLE) { stopSelf(); return START_NOT_STICKY; }
        running = true;
        main.removeCallbacks(checkpoint);
        checkpoint.run();
        return START_STICKY;
    }

    private final Runnable checkpoint = new Runnable() {
        @Override public void run() {
            huddle.saveRoom(true);
            main.postDelayed(this, 30000);
        }
    };

    @Override public void onTaskRemoved(Intent root) {
        huddle.saveRoom(true);
        dev.player.huddle.core.Diag.log("background", "task removed, keeping room");
    }

    @Override public void onHuddleChanged() {
        updateWake();
        updateWifi();
        if (huddle.role() == Huddle.IDLE) { running = false; stopSelf(); return; }
        huddle.saveRoom(false);
        String text = text();
        if (text.equals(shown)) return;
        getSystemService(NotificationManager.class).notify(ID, build());
    }

    @Override public void onSeeked(int position) { huddle.saveRoom(true); }

    @Override public void onPlayStateChanged(boolean playing) { updateWake(); huddle.saveRoom(false); }

    // Playing music already keeps the phone awake. Hold the lock only while paused in a session.
    private void updateWake() {
        if (wakeLock == null) return;
        boolean want = huddle.role() != Huddle.IDLE && !Player.get().isPlaying();
        if (want && !wakeLock.isHeld()) wakeLock.acquire();
        else if (!want && wakeLock.isHeld()) wakeLock.release();
    }

    // An empty room needs no quick Wi-Fi. Normal Wi-Fi still lets phones find and join it.
    // Before Android 10 this lock can also keep Wi-Fi on, so always hold it there.
    private void updateWifi() {
        if (wifiLock == null) return;
        boolean want = huddle.role() != Huddle.IDLE && (Build.VERSION.SDK_INT < 29
                || huddle.role() != Huddle.HOSTING || huddle.connectedCount() > 1 || !huddle.requests().isEmpty());
        if (want && !wifiLock.isHeld()) wifiLock.acquire();
        else if (!want && wifiLock.isHeld()) wifiLock.release();
    }

    private String text() {
        if (huddle.role() == Huddle.IDLE) return "Restoring Huddle…";
        if (huddle.role() == Huddle.JOINING && !huddle.reconnecting())
            return huddle.waitCode() >= 0 ? "Waiting for the host" : "Joining " + huddle.roomName() + "…";
        if (huddle.findingWifi() && huddle.slowLink() && !huddle.message().isEmpty()) return huddle.message();
        int n = huddle.connectedCount();
        if (huddle.role() == Huddle.HOSTING) return n <= 1 ? "Waiting for others to join" : n + " phones listening";
        String s = huddle.syncText();
        return s.isEmpty() ? "Listening with " + huddle.roomName() : s;
    }

    private Notification build() {
        shown = text();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, HuddleActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent leave = PendingIntent.getService(this, 1, new Intent(this, HuddleService.class).setAction(ACTION_LEAVE),
                PendingIntent.FLAG_IMMUTABLE);
        String title = huddle.role() == Huddle.HOSTING ? "Hosting a " + Huddle.NAME : Huddle.NAME + " · " + huddle.roomName();
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_huddle)
                .setContentTitle(title)
                .setContentText(shown)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_huddle),
                        huddle.role() == Huddle.HOSTING ? "End" : "Leave", leave).build())
                .build();
    }

    @Override public void onDestroy() {
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        main.removeCallbacks(refresh);
        main.removeCallbacks(checkpoint);
        huddle.removeListener(this);
        Player.get().removeListener(this);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
        running = false;
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
