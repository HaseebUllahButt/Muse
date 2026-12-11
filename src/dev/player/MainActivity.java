package dev.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.playback.Player;

public class MainActivity extends Activity implements Player.Listener {
    private static final int REQ_PERMS = 1;
    private Player player;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        player = Player.init(this);
        handleDebugIntent(getIntent());
        requestPermissionsIfNeeded();
        buildDebugScreen();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleDebugIntent(i);
    }

    @Override protected void onDestroy() {
        player.removeListener(this);
        super.onDestroy();
    }

    private void requestPermissionsIfNeeded() {
        if (Library.hasPermission(this)) { Library.get().load(this, this::refresh); return; }
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[] { Library.permission(), "android.permission.POST_NOTIFICATIONS" }
                : new String[] { Library.permission() };
        requestPermissions(perms, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERMS && Library.hasPermission(this)) Library.get().load(this, this::refresh);
    }

    // ---- TEMP debug screen (for testing playback until the real UI lands) ----

    /** adb: am start -n dev.player/.MainActivity --ez debug_mute true */
    private void handleDebugIntent(Intent i) {
        if (i != null && i.hasExtra("debug_mute")) player.setDebugMute(i.getBooleanExtra("debug_mute", false));
    }

    private void buildDebugScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 120, 40, 40);
        status = new TextView(this);
        status.setTextSize(18);
        root.addView(status);
        addButton(root, "Play all", () -> player.play(Library.get().songs(), 0));
        addButton(root, "Prev", player::prev);
        addButton(root, "Play/Pause", player::toggle);
        addButton(root, "Next", player::next);
        addButton(root, "Shuffle", () -> player.setShuffle(!player.getShuffle()));
        addButton(root, "Repeat", player::cycleRepeat);
        addButton(root, "Next album", player::nextCategory);
        addButton(root, "Seek near end", () -> player.seekTo(player.getDuration() - 3000));
        addButton(root, "Hold FF 2 s", () -> {
            player.startSeekFastForward();
            status.postDelayed(() -> { player.stopSeek(); refresh(); }, 2000);
        });
        setContentView(root);
        player.addListener(this);
        refresh();
    }

    private void addButton(LinearLayout root, String label, Runnable r) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setOnClickListener(v -> { r.run(); refresh(); });
        root.addView(btn);
    }

    private void refresh() {
        if (status == null) return;
        Library lib = Library.get();
        Song s = player.getCurrent();
        status.setText("Songs: " + lib.songs().size() + "  Albums: " + lib.albums().size()
                + "  Folders: " + lib.folders().size()
                + "\nNow: " + (s == null ? "-" : s.toString())
                + "\nQueue: " + (player.getIndex() + 1) + "/" + player.getQueue().size()
                + (player.isPlaying() ? "  playing" : "  paused")
                + "  pos " + player.getPosition() / 1000 + "/" + player.getDuration() / 1000
                + "  shuffle " + player.getShuffle() + "  repeat " + player.getRepeat());
    }

    @Override public void onTrackChanged(Song song, int direction) { refresh(); }
    @Override public void onPlayStateChanged(boolean playing) { refresh(); }
    @Override public void onQueueChanged() { refresh(); }
    @Override public void onShuffleRepeatChanged() { refresh(); }
}
