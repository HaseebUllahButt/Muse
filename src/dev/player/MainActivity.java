package dev.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowInsetsController;

import dev.player.library.Library;
import dev.player.playback.Player;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;
    private Player player;
    private MainScreen screen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        player = Player.init(this);
        handleDebugIntent(getIntent());
        screen = new MainScreen(this);
        setContentView(screen);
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

    private void requestPermissionsIfNeeded() {
        if (Library.hasPermission(this)) { Library.get().load(this, null); return; }
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[] { Library.permission(), "android.permission.POST_NOTIFICATIONS" }
                : new String[] { Library.permission() };
        requestPermissions(perms, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERMS && Library.hasPermission(this)) Library.get().load(this, null);
    }

    /** Debug only. adb: am start -n dev.player/.MainActivity --ez debug_mute true */
    private void handleDebugIntent(Intent i) {
        if (i != null && i.hasExtra("debug_mute")) player.setDebugMute(i.getBooleanExtra("debug_mute", false));
    }
}
