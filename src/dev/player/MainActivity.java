package dev.player;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Window;
import android.view.WindowInsetsController;

import dev.player.library.Library;
import dev.player.library.MusicFolders;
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
        if (Library.hasPermission(this)) { Library.get().load(this, null); folderStepIfNeeded(); return; }
        screen.showPermissionScreen(false, this::askPermissions);
    }

    /** First launch, step 2: choose the music folder (skipped once one is chosen). */
    private void folderStepIfNeeded() {
        if (!Prefs.get(this).getStringSet(Prefs.MUSIC_FOLDERS, java.util.Collections.emptySet()).isEmpty()) {
            screen.hidePermissionScreen();
            return;
        }
        if (Prefs.bool(this, "folder_step_skipped", false)) { screen.hidePermissionScreen(); return; }
        screen.showFolderStep(this::pickMusicFolder, () -> {
            Prefs.get(this).edit().putBoolean("folder_step_skipped", true).apply();
            screen.hidePermissionScreen();
        });
    }

    /**
     * Hook: lets the user pick a music folder with the system picker. The result arrives in
     * onActivityResult (MusicFolders.REQ_PICK).
     */
    public void pickMusicFolder() {
        try {
            startActivityForResult(MusicFolders.pickIntent(), MusicFolders.REQ_PICK);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, "No folder picker on this phone", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        // the music-folder picker (from the first-launch step or the library's Music folders page)
        if (LibraryPages.onActivityResult(code, result, data) && code == MusicFolders.REQ_PICK
                && result == RESULT_OK && MusicFolders.isChosen(this)) screen.hidePermissionScreen();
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
            Library.get().load(this, null);
            folderStepIfNeeded();
        } else {
            screen.showPermissionScreen(!shouldShowRequestPermissionRationale(Library.permission()), this::askPermissions);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        // Back from the app's settings page with access granted.
        if (screen.hasPermissionScreen() && Library.hasPermission(this) && !screen.isFolderStep()) {
            Library.get().load(this, null);
            folderStepIfNeeded();
        }
    }

    /** Debug only. adb: am start -n dev.player/.MainActivity --ez debug_mute true */
    private void handleDebugIntent(Intent i) {
        // Debug only (test copies): set the music folder without the system picker.
        // adb: am start -n <pkg>/dev.player.MainActivity --es debug_music_folder /storage/XXXX-XXXX/Music
        if (i != null && i.hasExtra("debug_music_folder") && player != null && i.getBooleanExtra("debug_mute", player.isDebugMute())) {
            java.util.HashSet<String> set = new java.util.HashSet<>(dev.player.library.MusicFolders.get(this));
            set.add(i.getStringExtra("debug_music_folder"));
            Prefs.get(this).edit().putStringSet(Prefs.MUSIC_FOLDERS, set).apply();
            dev.player.library.Library.get().reload(this, null);
        }
        if (i != null && i.hasExtra("debug_mute")) player.setDebugMute(i.getBooleanExtra("debug_mute", false));
        // Debug only: --ei debug_shrink_dp 180 pretends the screen is that much shorter (small-phone check).
        if (i != null && i.hasExtra("debug_shrink_dp") && screen != null)
            screen.setDebugShrink(Math.round(i.getIntExtra("debug_shrink_dp", 0) * getResources().getDisplayMetrics().density));
        if (i != null && i.hasExtra("debug_flags") && screen != null) {
            dev.player.ui.Ui.debugFlags = i.getIntExtra("debug_flags", 0);
            int f = dev.player.ui.Ui.debugFlags;
            getWindow().setBackgroundDrawable((f & 2) != 0 ? null : new android.graphics.drawable.ColorDrawable(0xFF000000));
            screen.applyDebugFlags(f);
        }
        // Debug only: --es debug_folder /storage/XXXX/Music sets the music folder without the system picker.
        if (i != null && i.hasExtra("debug_folder") && screen != null) {
            String f = i.getStringExtra("debug_folder");
            if (f != null && !MusicFolders.get(this).contains(f)) {
                java.util.Set<String> set = MusicFolders.get(this);
                set.add(f);
                Prefs.get(this).edit().putStringSet(Prefs.MUSIC_FOLDERS, set).apply();
                Library.get().reload(this, null);
            }
            if (MusicFolders.isChosen(this)) screen.hidePermissionScreen();
        }
    }
}
