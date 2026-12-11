package dev.player.fx;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Window;

import dev.player.Prefs;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.playback.Player;

import java.util.List;

/**
 * TEMPORARY test hook for the fx branch (not for shipping). Always silent (debug mute).
 * adb shell am start -n dev.player.fx/dev.player.fx.FxTestActivity [--ez sleep true] [--ez play true]
 *   [--ei crossfade 5000] [--ei seek_end 9000] [--ef speed 1.5] [--el sleep_ms 60000]
 */
public class FxTestActivity extends Activity {
    private static final String TAG = "FxTest";
    private final Handler h = new Handler(Looper.getMainLooper());
    private Player player;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        player = Player.init(this);
        player.setDebugMute(true);
        setContentView(new EqScreen(this, this::finish));
        handle(getIntent());
        h.post(log);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handle(i); }

    @Override protected void onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy(); }

    private void handle(Intent i) {
        player.setDebugMute(true);
        if (i.hasExtra("crossfade")) Prefs.get(this).edit().putInt(Prefs.CROSSFADE_MS, i.getIntExtra("crossfade", 0)).apply();
        if (i.hasExtra("speed")) player.setSpeed(i.getFloatExtra("speed", 1f));
        if (i.hasExtra("eq_on")) Eq.get(this).setEnabled(i.getBooleanExtra("eq_on", true));
        if (i.hasExtra("preset")) Eq.get(this).apply(Eq.get(this).find(i.getStringExtra("preset")));
        if (i.getBooleanExtra("sleep", false)) SleepTimerDialog.show(this);
        if (i.hasExtra("sleep_ms")) SleepTimer.get(this).start(i.getLongExtra("sleep_ms", 60000));
        if (i.getBooleanExtra("after_song", false)) SleepTimer.get(this).startAfterSong();
        if (i.getBooleanExtra("play", false)) {
            int seekEnd = i.getIntExtra("seek_end", 0);
            Runnable go = () -> {
                List<Song> s = Library.get().songs();
                if (s.isEmpty()) { Log.i(TAG, "no songs"); return; }
                player.play(s.subList(0, Math.min(5, s.size())), 0);
                if (seekEnd > 0) h.postDelayed(() -> player.seekTo(player.getDuration() - seekEnd), 800);
            };
            if (Library.get().isLoaded()) go.run(); else Library.get().load(this, go);
        }
        if (i.getBooleanExtra("pause", false)) player.pause();
        if (i.getBooleanExtra("next", false)) player.next();
    }

    private final Runnable log = new Runnable() {
        @Override public void run() {
            Song s = player.getCurrent();
            SleepTimer t = SleepTimer.get(FxTestActivity.this);
            Log.i(TAG, "eq: " + Eq.get(FxTestActivity.this).debugState() + " | playing=" + player.isPlaying()
                    + " song=" + (s == null ? "-" : s.title) + " pos=" + player.getPosition() + "/" + player.getDuration()
                    + " speed=" + player.getSpeed()
                    + (s == null ? "" : " plays=" + dev.player.library.Stats.get(FxTestActivity.this).count(s.id)) + (t.isActive() ? " sleep=" + t.remainingText() : ""));
            h.postDelayed(this, 2000);
        }
    };
}
