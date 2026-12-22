package dev.player;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import dev.player.playback.Player;

public final class BackgroundPlayback {
    private static boolean checked;

    public static boolean cleanerStoppedMuse(Context c) {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            var exits = c.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(c.getPackageName(), 0, 1);
            return !exits.isEmpty() && "OneKeyClean".equals(exits.get(0).getDescription());
        } catch (RuntimeException ignored) { return false; }
    }

    static void onLaunch(Context c, Player player) {
        if (checked) return;
        checked = true;
        if (!cleanerStoppedMuse(c)) return;
        player.recoverPlayback();
        if (!Prefs.bool(c, "shown_cleaner_help", false)) {
            Prefs.get(c).edit().putBoolean("shown_cleaner_help", true).apply();
            show(c);
        }
    }

    public static void show(Context c) {
        boolean xiaomi = "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
                || "Redmi".equalsIgnoreCase(Build.BRAND) || "POCO".equalsIgnoreCase(Build.BRAND);
        String instructions = xiaomi
                ? "Clear all can stop music and Huddle. Open Security, then Settings, Boost speed and Lock apps. Turn on Muse."
                : "You can swipe Muse away and keep listening. If the phone stops music or Huddle, open the app settings and allow background battery use.";
        var dialog = new AlertDialog.Builder(c).setTitle("Keep listening")
                .setMessage(instructions + "\n\nUse the player controls to stop music. Tap Leave or End Huddle to disconnect.")
                .setNegativeButton("Close", null)
                .setPositiveButton("App settings", (d, w) -> c.startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()))));
        if (xiaomi) {
            Intent security = c.getPackageManager().getLaunchIntentForPackage("com.miui.securitycenter");
            if (security != null) dialog.setNeutralButton("Security", (d, w) -> c.startActivity(security));
        }
        dialog.show();
    }
}
