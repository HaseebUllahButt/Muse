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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import dev.player.Prefs;

import dev.player.R;
import dev.player.library.ArtLoader;
import dev.player.library.Song;

/**
 * Keeps playback alive in the background: foreground notification, lock screen and
 * headset/Bluetooth buttons (MediaSession), and pause when headphones are unplugged.
 */
public class PlaybackService extends Service implements Player.Listener {
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final int ART_SIZE = 512;
    /** Stay foreground this long after pausing. Some phones (Infinix) delete a paused media
     *  notification at once if it is not foreground, which would drop the lock-screen controls. */
    private static final long PAUSED_FOREGROUND_MS = 10 * 60 * 1000;
    private static final String ACTION_TOGGLE = "dev.player.TOGGLE", ACTION_NEXT = "dev.player.NEXT",
            ACTION_PREV = "dev.player.PREV", ACTION_DISMISS = "dev.player.DISMISS";
    /** Presses closer together than this count as one double or triple press. */
    private static final long MULTI_PRESS_MS = 400;

    private Player player;
    private MediaSession session;

    /** Turns the media session on or off (off in silent test mode). */
    void setSessionActive(boolean on) { if (session != null) session.setActive(on); }
    private NotificationManager nm;
    private Bitmap art;
    private Song artSong;
    private boolean foreground;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable leaveForeground = () -> {
        if (player.isPlaying() || !foreground) return;
        stopForeground(false);
        foreground = false;
        nm.notify(NOTIFICATION_ID, buildNotification());
    };

    private int presses;
    private final Runnable pressDone = () -> {
        int n = presses;
        presses = 0;
        if (n == 1) player.toggle();
        else if (n == 2) player.next();
        else if (n >= 3) player.previousSong();
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (player.isPlaying()) player.pause(); }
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
            @Override public void onStop() { player.pause(); }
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
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        foreground = true;
        updateMetadata();
        updateState();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_TOGGLE.equals(a)) player.toggle();
        else if (ACTION_NEXT.equals(a)) player.next();
        else if (ACTION_PREV.equals(a)) player.prev();
        else if (ACTION_DISMISS.equals(a) && !player.isPlaying()) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(leaveForeground);
        handler.removeCallbacks(pressDone);
        player.removeListener(this);
        player.detach(this);
        unregisterReceiver(noisy);
        session.release();
        stopForeground(true);
        nm.cancel(NOTIFICATION_ID);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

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

    @Override public void onTrackChanged(Song song, int direction) {
        if (song == null) { stopSelf(); return; }
        updateMetadata();
        updateState();
    }

    @Override public void onPlayStateChanged(boolean playing) { updateState(); }

    /** Refreshes the session state and the notification. */
    void updateState() {
        Song s = player.getCurrent();
        int state = s == null ? PlaybackState.STATE_NONE
                : player.isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(state, player.getPosition(), player.isPlaying() ? player.getSpeed() : 0f, SystemClock.elapsedRealtime())
                .build());
        Notification n = buildNotification();
        if (player.isPlaying()) {
            handler.removeCallbacks(leaveForeground);
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            foreground = true;
        } else {
            nm.notify(NOTIFICATION_ID, n);
            if (foreground && !handler.hasCallbacks(leaveForeground)) {
                handler.postDelayed(leaveForeground, PAUSED_FOREGROUND_MS);
            }
        }
    }

    private void updateMetadata() {
        Song s = player.getCurrent();
        if (s == null) return;
        if (s != artSong) {
            artSong = s;
            ArtLoader loader = ArtLoader.get(this);
            art = loader.getCached(s, ART_SIZE);
            if (art == null && !loader.knownMissing(s, ART_SIZE)) {
                loader.load(s, ART_SIZE, b -> {
                    if (s != artSong || session == null) return;
                    art = b;
                    updateMetadata();
                    updateState();
                });
            }
        }
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album)
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, s.albumArtist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, player.getDuration());
        if (art != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(m.build());
    }

    // ---- Notification ----

    private Notification buildNotification() {
        Song s = player.getCurrent();
        boolean playing = player.isPlaying();
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(s == null ? "" : s.title)
                .setContentText(s == null ? "" : s.artist)
                .setSubText(s == null ? null : s.album)
                .setLargeIcon(art)
                .setContentIntent(openAppIntent())
                .setDeleteIntent(action(ACTION_DISMISS, 4))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(button(R.drawable.ic_prev, "Previous", ACTION_PREV, 1))
                .addAction(button(playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        playing ? "Pause" : "Play", ACTION_TOGGLE, 2))
                .addAction(button(R.drawable.ic_next, "Next", ACTION_NEXT, 3))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session == null ? null : session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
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
