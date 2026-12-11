package dev.player.lyrics;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Window;

import dev.player.Prefs;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.tags.TagReader;
import dev.player.tags.Tags;
import dev.player.ui.Ui;

import java.util.Locale;

/**
 * TEMPORARY test hook (lyrics branch only; the lead drops it at merge). Never plays audio:
 * a fake clock drives the lyrics screen.
 * adb shell am start -n PKG/dev.player.lyrics.LyricsTestActivity --es q "Here She Comes" --ei pos 60000 --ez play true
 * Extras: q (path/title substring), pos (ms), play (clock runs), offline (simulate no network),
 * online (sets Prefs.LYRICS_ONLINE), clear (forget the online cache), scan (log tags of all songs).
 */
public class LyricsTestActivity extends Activity {
    private static final String TAG = "LyricsTest";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handle(i);
    }

    private void handle(Intent i) {
        LrcLib.simulateOffline = i.getBooleanExtra("offline", false);
        if (i.hasExtra("online")) Prefs.get(this).edit().putBoolean(Prefs.LYRICS_ONLINE, i.getBooleanExtra("online", true)).commit();
        if (i.getBooleanExtra("clear", false)) deleteDir(new java.io.File(getFilesDir(), "lyrics"));
        String q = i.getStringExtra("q");
        int pos = i.getIntExtra("pos", 0);
        boolean play = i.getBooleanExtra("play", false);
        boolean scan = i.getBooleanExtra("scan", false);
        boolean words = i.getBooleanExtra("words", false);
        if (i.hasExtra("scale")) Prefs.get(this).edit().putFloat(LyricsScreen.PREF_TEXT_SCALE, i.getFloatExtra("scale", 1f)).commit();
        if (i.getBooleanExtra("player", false)) {
            // The real app path: the screen follows Player by itself (nothing is played here).
            dev.player.playback.Player.init(this);
            setContentView(new LyricsScreen(this, this::finish));
            return;
        }
        Library.get().load(this, () -> {
            if (scan) { scan(); return; }
            Song s = find(q);
            Log.i(TAG, "song " + (s == null ? "none" : s.path));
            long t0 = SystemClock.uptimeMillis();
            Lyrics.has(this, s, ok -> Log.i(TAG, "has " + ok + " in " + (SystemClock.uptimeMillis() - t0) + " ms, cached now " + Lyrics.hasCached(s)));
            dev.player.tags.TagReader.formatLine(s, line -> Log.i(TAG, "formatLine " + line));
            FakeSource src = new FakeSource(s, pos, play);
            LyricsScreen screen = new LyricsScreen(this, this::finish, src);
            setContentView(screen);
            if (words && s != null) Lyrics.load(this, s, false, r -> {
                if (r.doc != null && r.doc.synced) screen.showDoc(withWords(r.doc), "Word timing demo");
            });
        });
    }

    private Song find(String q) {
        if (q == null) return null;
        String k = q.toLowerCase(Locale.ROOT);
        for (Song s : Library.get().songs()) if (s.path.toLowerCase(Locale.ROOT).contains(k)) return s;
        return null;
    }

    private void scan() {
        new Thread(() -> {
            long t0 = SystemClock.uptimeMillis();
            int n = 0, withLyrics = 0;
            for (Song s : Library.get().songs()) {
                long a = SystemClock.uptimeMillis();
                Tags t = TagReader.read(s.path);
                Lyrics.Result r = Lyrics.local(s);
                n++;
                if (r != null) withLyrics++;
                Log.i(TAG, "SCAN " + t.formatLine() + " | rg " + t.trackGain + " | "
                        + (r == null ? "-" : (r.source == Lyrics.SRC_FILE ? "lrc" : "tags") + (r.doc.synced ? " synced " : " plain ")
                        + r.doc.lines.size() + (r.doc.hasWords ? " words" : "")) + " | " + (SystemClock.uptimeMillis() - a) + "ms | lrc " + (Lyrics.readLrc(s.path) != null) + " | " + s.fileName());
            }
            Log.i(TAG, "SCAN DONE " + n + " songs, " + withLyrics + " with local lyrics, " + (SystemClock.uptimeMillis() - t0) + " ms");
        }).start();
    }

    /** Spreads each line's time over its words, to show word-by-word highlighting. */
    private static LyricsDoc withWords(LyricsDoc d) {
        StringBuilder b = new StringBuilder();
        for (LyricsDoc.Line l : d.lines) {
            b.append('[').append(stamp(l.time)).append(']');
            String[] ws = l.text.split(" ");
            int span = Math.min(l.end == Integer.MAX_VALUE ? 3000 : l.end - l.time, 4000);
            for (int k = 0; k < ws.length; k++) b.append('<').append(stamp(l.time + span * k / ws.length)).append('>').append(ws[k]).append(' ');
            b.append('\n');
        }
        return LrcParser.parse(b.toString());
    }

    private static String stamp(int ms) {
        return String.format(Locale.ROOT, "%02d:%02d.%03d", ms / 60000, (ms / 1000) % 60, ms % 1000);
    }

    private static void deleteDir(java.io.File d) {
        java.io.File[] fs = d.listFiles();
        if (fs != null) for (java.io.File f : fs) f.delete();
    }

    /** A pretend player: a song and a clock. No sound. */
    private static final class FakeSource implements LyricsScreen.Source {
        private final Song song;
        private final boolean play;
        private int base;
        private long at;
        private Runnable onTick;

        FakeSource(Song s, int pos, boolean play) {
            this.song = s;
            this.base = pos;
            this.play = play;
            this.at = SystemClock.uptimeMillis();
        }

        @Override public Song current() { return song; }
        @Override public int position() { return play ? base + (int) (SystemClock.uptimeMillis() - at) : base; }
        @Override public boolean playing() { return play; }

        @Override public void seekTo(int ms) {
            base = ms;
            at = SystemClock.uptimeMillis();
            if (onTick != null) onTick.run();
        }

        @Override public void listen(Runnable onTrack, Runnable onTick) { this.onTick = onTick; }
        @Override public void unlisten() { onTick = null; }
    }
}
