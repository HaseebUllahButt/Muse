package dev.player.playback;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import dev.player.Prefs;

import dev.player.R;
import dev.player.library.ArtLoader;
import dev.player.library.Song;

/**
 * Keeps playback alive in the background: foreground notification, lock screen and
 * headset/Bluetooth buttons (MediaSession), and pause when headphones are unplugged.
 * Building the notification and sending it and the session data (with the art bitmap) to the system
 * takes 5-35 ms, so that runs on a background thread ({@link #BG}); a song change or play/pause
 * never freezes the screen.
 */
public class PlaybackService extends Service implements Player.Listener {
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final String ACTION_CLOSE = "dev.player.CLOSE";
    private static final String CLOSE_LABEL = "Stop and close";
    private static final int ART_SIZE = 512;
    /** Stay foreground this long after pausing. Some phones (Infinix) delete a paused media
     *  notification at once if it is not foreground, which would drop the lock-screen controls. */
    private static final long PAUSED_FOREGROUND_MS = 10 * 60 * 1000;
    private static final String ACTION_TOGGLE = "dev.player.TOGGLE", ACTION_NEXT = "dev.player.NEXT",
            ACTION_PREV = "dev.player.PREV";
    /** Presses closer together than this count as one double or triple press. */
    private static final long MULTI_PRESS_MS = 400;

    private Player player;
    private MediaSession session;

    /** Turns the media session on or off (off in silent test mode). */
    void setSessionActive(boolean on) { if (session != null) session.setActive(on); }
    private NotificationManager nm;
    private Bitmap art;
    private Song artSong;
    private boolean foreground, leavePending;

    private void showForeground() {
        Notification notice = buildNotification(snap());
        if (android.os.Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIFICATION_ID, notice);
    }
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable leaveForeground = () -> {
        leavePending = false;
        if (player.isPlaying() || !foreground) return;
        // Paused by a call that should resume after it: stay ready, as Android 12+ may not let us back.
        if (player.resumePending()) { leavePending = true; handler.postDelayed(this.leaveForeground, PAUSED_FOREGROUND_MS); return; }
        stopForeground(false);
        foreground = false;
        push();
    };

    /** What the notification and session show; made on the main thread, sent on BG. */
    private static final class Snap {
        Song song;
        Bitmap art;
        boolean playing;
        int position, duration;
        float speed;
        long at;
    }

    private static final ExecutorService BG = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "media-notify");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<Snap> pending = new AtomicReference<>();
    private volatile boolean closing;
    // BG thread only: what was last sent as metadata.
    private Song sentSong;
    private Bitmap sentArt;
    private int sentDuration = -1;

    private int presses;
    private final Runnable pressDone = () -> {
        int n = presses;
        presses = 0;
        if (n == 1) player.toggle();
        else if (n == 2) player.next();
        else if (n >= 3) player.previousSong();
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (player.isPlaying()) player.pause();
            else player.cancelResume();   // unplugged during a call: do not come back on the loudspeaker
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        player = Player.init(this);
        nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        session = new MediaSession(this, "player");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { player.resume(); }
            @Override public void onPause() { player.pause(); }
            @Override public void onStop() { stopPlayback(); }
            @Override public void onCustomAction(String action, Bundle extras) {
                if (ACTION_CLOSE.equals(action)) stopPlayback();
            }
            @Override public void onSkipToNext() { player.next(); }
            @Override public void onSkipToPrevious() { player.prev(); }
            @Override public void onSeekTo(long pos) { player.seekTo((int) pos); }
            @Override public boolean onMediaButtonEvent(Intent i) {
                return onHeadsetButton(i) || super.onMediaButtonEvent(i);
            }
        });
        session.setSessionActivity(openAppIntent());
        // Silent test copies must never take the lock screen or headset buttons from the owner's player.
        session.setActive(!player.isDebugMute());

        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        player.addListener(this);
        player.attach(this);

        // Started with startForegroundService, so go foreground right away.
        loadArt();
        showForeground();
        foreground = true;
        updateState();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (closing) { stopSelf(); return START_NOT_STICKY; }
        if (intent == null) {
            if (!player.isPlaying() && !player.recoverPlayback()) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        String a = intent.getAction();
        if (ACTION_TOGGLE.equals(a)) player.toggle();
        else if (ACTION_NEXT.equals(a)) player.next();
        else if (ACTION_PREV.equals(a)) player.prev();
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent root) {
        if (!closing) player.savePosition();
    }

    /** A late tap or a second dismiss must never start a new foreground service. */
    public static final class CloseReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            PlaybackService service = Player.currentService();
            if (service != null && ACTION_CLOSE.equals(intent.getAction())) service.stopPlayback();
        }
    }

    private void stopPlayback() {
        if (closing) return;
        closing = true;
        pending.set(null);
        handler.removeCallbacks(settleClock);
        handler.removeCallbacks(leaveForeground);
        handler.removeCallbacks(pressDone);
        session.setCallback(null);
        player.stopFromNotification();
        session.setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_STOPPED, player.getPosition(), 0f).build());
        session.setActive(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        nm.cancel(NOTIFICATION_ID);
        stopSelf();
    }

    @Override public void onDestroy() {
        closing = true;
        handler.removeCallbacks(settleClock);
        handler.removeCallbacks(leaveForeground);
        handler.removeCallbacks(pressDone);
        player.removeListener(this);
        player.detach(this);
        unregisterReceiver(noisy);
        stopForeground(STOP_FOREGROUND_REMOVE);
        final MediaSession s = session;
        BG.execute(() -> {           // after any update still queued, so the notification stays gone
            s.release();
            nm.cancel(NOTIFICATION_ID);
        });
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /** True while the playback notification is foreground (Android 12+ allows playing again from the background). */
    boolean isForeground() { return foreground && !closing; }

    /** Headset button: 1 press = play/pause, 2 = next, 3 = previous (Prefs.HEADSET_MULTI_PRESS). */
    private boolean onHeadsetButton(Intent i) {
        KeyEvent e = i == null ? null : i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (e == null) return false;
        int code = e.getKeyCode();
        if (code != KeyEvent.KEYCODE_HEADSETHOOK && code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() > 0) return true;
        if (!Prefs.bool(this, Prefs.HEADSET_MULTI_PRESS, true)) { player.toggle(); return true; }
        presses++;
        handler.removeCallbacks(pressDone);
        if (presses >= 3) pressDone.run(); else handler.postDelayed(pressDone, MULTI_PRESS_MS);
        return true;
    }

    // ---- Player events ----

    @Override public void onDetailsChanged(Song song) { artSong = null; loadArt(); updateState(); }

    @Override public void onTrackChanged(Song song, int direction) {
        if (song == null) { stopSelf(); return; }
        loadArt();
        updateState();
    }

    @Override public void onPlayStateChanged(boolean playing) { updateState(); }

    /** Refreshes the session state and the notification (sent in the background). */
    void updateState() {
        if (closing) return;
        if (player.isPlaying()) {
            leavePending = false;
            handler.removeCallbacks(leaveForeground);
            if (!foreground) {      // rare (first play, or long after a pause): must happen here
                try {
                    showForeground();
                    foreground = true;
                } catch (IllegalStateException e) {
                    // Android 12+ refuses this from the background. Pause rather than play with no notification.
                    android.util.Log.w("PlaybackService", "cannot show the notification, pausing", e);
                    handler.post(player::pauseNoNotification);
                }
            }
        } else if (foreground && !leavePending) {
            leavePending = true;
            handler.postDelayed(leaveForeground, PAUSED_FOREGROUND_MS);
        }
        push();
    }

    /** Picks up the art for the current song (loaded in the background if needed). */
    private void loadArt() {
        Song s = player.getCurrent();
        if (s == null || s == artSong) return;
        artSong = s;
        ArtLoader loader = ArtLoader.get(this);
        art = loader.getCached(s, ART_SIZE);
        if (art == null && !loader.knownMissing(s, ART_SIZE)) {
            loader.load(s, ART_SIZE, b -> {
                if (s != artSong || closing) return;
                art = b;
                push();
            });
        }
    }

    private Snap snap() {
        Snap n = new Snap();
        n.song = player.getCurrent();
        n.art = n.song == artSong ? art : null;
        n.playing = player.isPlaying();
        n.position = player.getPosition();
        n.at = SystemClock.elapsedRealtime();
        n.duration = player.getDuration();
        n.speed = n.playing ? player.sessionSpeed() : 0f;
        return n;
    }

    // Correct the clock as soon as the player finishes a transition. Cold output
    // devices can take longer, so keep one delayed check without polling.
    private Snap clockAnchor;
    private final Runnable settleClock = this::refreshClock;
    void refreshClock() {
        if (closing || clockAnchor == null) return;
        Snap before = clockAnchor;
        Snap now = snap();
        long expected = before.position + Math.round((now.at - before.at) * before.speed);
        if (now.song != before.song || now.playing != before.playing) return;
        if (now.speed == before.speed && Math.abs(now.position - expected) <= 15) return;
        clockAnchor = now;
        enqueue(now);
        if (before.speed == 0f && now.speed > 0f) {
            handler.removeCallbacks(settleClock);
            handler.postDelayed(settleClock, 500);
        }
    }

    private void push() {
        handler.removeCallbacks(settleClock);
        clockAnchor = snap();
        enqueue(clockAnchor);
        if (!clockAnchor.playing || clockAnchor.speed > 0f) handler.postDelayed(settleClock, 500);
    }

    /** Sends the newest state on BG; states not sent yet are replaced, not queued. */
    private void enqueue(Snap state) {
        if (pending.getAndSet(state) != null) return;
        BG.execute(() -> {
            Snap n = pending.getAndSet(null);
            if (n == null || closing) return;
            try {
                send(n);
            } catch (RuntimeException e) {
                android.util.Log.w("PlaybackService", "update failed", e);
            }
        });
    }

    /** BG thread: session state, metadata (when changed) and the notification. */
    private void send(Snap n) {
        Song s = n.song;
        int state = s == null ? PlaybackState.STATE_NONE : n.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .addCustomAction(ACTION_CLOSE, CLOSE_LABEL, R.drawable.muse_close)
                .setState(state, n.position, n.speed, n.at)
                .build());
        if (s != null && (s != sentSong || n.art != sentArt || n.duration != sentDuration)) {
            sentSong = s;
            sentArt = n.art;
            sentDuration = n.duration;
            MediaMetadata.Builder m = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, s.albumArtist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, n.duration);
            if (n.art != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, n.art);
            session.setMetadata(m.build());
        }
        // Also updates the foreground notification while the service is foreground.
        if (!closing) nm.notify(NOTIFICATION_ID, buildNotification(n));
    }

    // ---- Notification ----

    private Notification buildNotification(Snap n) {
        Song s = n.song;
        Bitmap art = n.art;
        boolean playing = n.playing;
        PendingIntent close = PendingIntent.getBroadcast(this, 5,
                new Intent(this, CloseReceiver.class).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(s == null ? "" : s.title)
                .setContentText(s == null ? "" : s.artist)
                .setSubText(s == null ? null : s.album)
                .setLargeIcon(art)
                .setContentIntent(openAppIntent())
                .setDeleteIntent(close)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(button(R.drawable.ic_prev, "Previous", ACTION_PREV, 1))
                .addAction(button(playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        playing ? "Pause" : "Play", ACTION_TOGGLE, 2))
                .addAction(button(R.drawable.ic_next, "Next", ACTION_NEXT, 3))
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.muse_close),
                        CLOSE_LABEL, close).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session == null ? null : session.getSessionToken())
                        .setShowActionsInCompactView(1, 2, 3));
        return b.build();
    }

    private Notification.Action button(int icon, String label, String action, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, action(action, code)).build();
    }

    private PendingIntent action(String action, int code) {
        Intent i = new Intent(this, PlaybackService.class).setAction(action);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent openAppIntent() {
        Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (i == null) i = new Intent();
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
