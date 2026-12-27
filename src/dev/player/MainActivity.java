package dev.player;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Window;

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
        if (IncomingAudio.accepts(getIntent()) && (b != null ||
                (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0))
            setIntent(new Intent(Intent.ACTION_MAIN));
        Window w = getWindow();
        Compat.edgeToEdge(w);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        if (TestMode.allowed(this) && getIntent().hasExtra("debug_name"))
            PlayerProfile.save(this, getIntent().getStringExtra("debug_name"));
        if (PlayerProfile.configured(this)) openPlayer();
        else PlayerProfile.welcome(this, () -> {
            openPlayer();
            dev.player.updates.Updates.opened(this);
        });
        Compat.lightBarIcons(w);
    }

    private void openPlayer() {
        if (Library.hasPermission(this)) Library.get().load(this, null); // read the songs while the screen is built
        player = Player.init(this);
        dev.player.huddle.Huddle.get(this).restoreRoom(false);
        handleDebugIntent(getIntent());
        screen = new MainScreen(this);
        setContentView(screen);
        if (!openAudio(getIntent())) {
            selectTab(getIntent());
            handleDebugIntent(getIntent());
            if (player.getCurrent() == null || !player.getCurrent().isPreview()) requestPermissionsIfNeeded();
            BackgroundPlayback.onLaunch(this, player);
        }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (screen == null) return;
        if (openAudio(i)) return;
        selectTab(i);
        handleDebugIntent(i);
    }

    private boolean openAudio(Intent i) {
        if (!IncomingAudio.accepts(i)) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (dev.player.huddle.Huddle.active()) {
            message("Leave Huddle first to play this audio privately.");
            return true;
        }
        IncomingAudio.open(this, i, song -> {
            if (isDestroyed() || isFinishing() || dev.player.huddle.Huddle.active()) {
                IncomingAudio.discard(song);
                return;
            }
            if (song == null) {
                message("Could not open this audio. Try sharing the file again.");
                requestPermissionsIfNeeded();
                return;
            }
            screen.showPreview();
            player.preview(song);
        });
        return true;
    }

    private void message(String text) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
    }

    private void selectTab(Intent intent) {
        if (intent.getData() != null && intent.getIntExtra("music_tab", -1) == dev.player.ui.TabBar.HUDDLE) {
            startActivity(new Intent(this, dev.player.huddle.HuddleActivity.class).setData(intent.getData()));
            intent.setData(null);
        } else if (intent.hasExtra("music_tab")) screen.selectTab(intent.getIntExtra("music_tab", 1));
    }

    @Override protected void onStop() {
        super.onStop();
        dev.player.updates.FullSpeed.prepare(this, null);
    }

    @Override protected void onDestroy() {
        if (screen != null) screen.release();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen == null || !screen.onBack()) moveTaskToBack(true);
    }

    /** First launch: a friendly screen explains why we need the music, then asks (with Huddle's extras). */
    private void requestPermissionsIfNeeded() {
        if (Library.hasPermission(this)) {
            Library.get().load(this, null);
            folderStepIfNeeded();
            return;
        }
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
            dev.player.updates.Updates.offerSetup(this);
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
        if (dev.player.updates.Updates.permissionResult(this, code)) return;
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
        // Only music access here. Huddle asks for its own permissions when the user opens it.
        requestPermissions(Library.permissions(), REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERMS) return;
        if (Library.hasPermission(this)) {
            Library.get().load(this, null);
            folderStepIfNeeded();
        } else {
            screen.showPermissionScreen(!shouldShowRequestPermissionRationale(Library.permission()), this::askPermissions);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (screen == null) return;
        dev.player.updates.Updates.opened(this);
        // Back from the app's settings page with access granted.
        if (screen.hasPermissionScreen() && Library.hasPermission(this) && !screen.isFolderStep()) {
            Library.get().load(this, null);
            folderStepIfNeeded();
        }
    }

    /** Debug only. adb: am start -n dev.player/.MainActivity --ez debug_mute true */
    private void handleDebugIntent(Intent i) {
        if (!TestMode.allowed(this)) return;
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
    }
}
