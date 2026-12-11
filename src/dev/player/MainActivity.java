package dev.player;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Window;
import android.view.WindowInsetsController;

import dev.player.library.Library;
import dev.player.playback.Player;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;
    private Player player;
    private MainScreen screen;
    private boolean asked;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        player = Player.init(this);
        dev.player.widget.WidgetUpdater.attach(this);
        handleDebugIntent(getIntent());
        screen = new MainScreen(this);
        setContentView(screen);
        handleDebugIntent(getIntent());
        WindowInsetsController c = w.getInsetsController();
        if (c != null) c.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        requestPermissionsIfNeeded();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleDebugIntent(i);
    }

    @Override protected void onDestroy() {
        screen.release();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (!screen.onBack()) moveTaskToBack(true);
    }

    /** First launch: a friendly screen explains why we need the music, then asks (with Huddle's extras). */
    private void requestPermissionsIfNeeded() {
        if (Library.hasPermission(this)) { Library.get().load(this, null); return; }
        screen.showPermissionScreen(false, this::askPermissions);
    }

    private void askPermissions() {
        // Asked before and the system will not show the prompt again: send the user to the app's settings.
        if (asked && !shouldShowRequestPermissionRationale(Library.permission())) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            return;
        }
        asked = true;
        dev.player.huddle.Huddle.setUp(this, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERMS) return;
        dev.player.huddle.Huddle.afterPermissions(this);
        if (Library.hasPermission(this)) {
            screen.hidePermissionScreen();
            Library.get().load(this, null);
        } else {
            screen.showPermissionScreen(!shouldShowRequestPermissionRationale(Library.permission()), this::askPermissions);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        // Back from the app's settings page with access granted.
        if (screen.hasPermissionScreen() && Library.hasPermission(this)) {
            screen.hidePermissionScreen();
            Library.get().load(this, null);
        }
    }

    /** Debug only. adb: am start -n dev.player/.MainActivity --ez debug_mute true */
    private void handleDebugIntent(Intent i) {
        if (i != null && i.hasExtra("debug_mute")) player.setDebugMute(i.getBooleanExtra("debug_mute", false));
        // Debug only: --ei debug_shrink_dp 180 pretends the screen is that much shorter (small-phone check).
        if (i != null && i.hasExtra("debug_shrink_dp") && screen != null)
            screen.setDebugShrink(Math.round(i.getIntExtra("debug_shrink_dp", 0) * getResources().getDisplayMetrics().density));
    }
}
