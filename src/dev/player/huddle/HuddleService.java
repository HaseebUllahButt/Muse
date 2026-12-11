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
import android.os.Build;
import android.os.IBinder;

import dev.player.R;

/** Keeps the session alive with the screen off, and keeps Wi-Fi quick (low delay). */
public class HuddleService extends Service implements Huddle.Listener {
    private static final String CHANNEL = "huddle", ACTION_LEAVE = "dev.player.HUDDLE_LEAVE";
    private static final int ID = 7;
    private Huddle huddle;
    private WifiManager.WifiLock wifiLock;
    private String shown = "";

    static void start(Context c) { c.startForegroundService(new Intent(c, HuddleService.class)); }

    static void stop(Context c) { c.stopService(new Intent(c, HuddleService.class)); }

    @Override public void onCreate() {
        super.onCreate();
        huddle = Huddle.get(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, Huddle.NAME, NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        int type = Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
        startForeground(ID, build(), type);
        WifiManager wm = getSystemService(WifiManager.class);
        wifiLock = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "huddle");
        wifiLock.acquire();
        huddle.addListener(this);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && ACTION_LEAVE.equals(i.getAction())) huddle.leave();
        else if (huddle.role() == Huddle.IDLE) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onHuddleChanged() {
        if (huddle.role() == Huddle.IDLE) { stopSelf(); return; }
        String text = text();
        if (text.equals(shown)) return;
        getSystemService(NotificationManager.class).notify(ID, build());
    }

    private String text() {
        int n = huddle.people().size();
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
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(shown)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_note),
                        huddle.role() == Huddle.HOSTING ? "End" : "Leave", leave).build())
                .build();
    }

    @Override public void onDestroy() {
        huddle.removeListener(this);
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
