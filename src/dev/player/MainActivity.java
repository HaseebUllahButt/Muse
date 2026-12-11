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
    private static final int REQ_PERMS = 1, REQ_FOLDER = 2;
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
     * onActivityResult (REQ_FOLDER).
     */
    public void pickMusicFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_FOLDER);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, "No folder picker on this phone", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_FOLDER || result != RESULT_OK || data == null || data.getData() == null) return;
        // LEAD: MusicFolders.handleResult(this, data)
        addFolderPlaceholder(data.getData());
        screen.hidePermissionScreen();
        Library.get().reload(this, null);
    }

    /** Placeholder until MusicFolders lands: maps "primary:Music" to /storage/emulated/0/Music and saves it. */
    private void addFolderPlaceholder(Uri tree) {
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
        int colon = id.indexOf(':');
        String vol = colon < 0 ? id : id.substring(0, colon), rel = colon < 0 ? "" : id.substring(colon + 1);
        String root = "primary".equalsIgnoreCase(vol) ? "/storage/emulated/0" : "/storage/" + vol;
        String path = rel.isEmpty() ? root : root + "/" + rel;
        java.util.Set<String> set = new java.util.HashSet<>(
                Prefs.get(this).getStringSet(Prefs.MUSIC_FOLDERS, java.util.Collections.emptySet()));
        set.add(path);
        Prefs.get(this).edit().putStringSet(Prefs.MUSIC_FOLDERS, set).apply();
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
        if (i != null && i.hasExtra("debug_mute")) player.setDebugMute(i.getBooleanExtra("debug_mute", false));
        // Debug only: --ei debug_shrink_dp 180 pretends the screen is that much shorter (small-phone check).
        if (i != null && i.hasExtra("debug_shrink_dp") && screen != null)
            screen.setDebugShrink(Math.round(i.getIntExtra("debug_shrink_dp", 0) * getResources().getDisplayMetrics().density));
    }
}
