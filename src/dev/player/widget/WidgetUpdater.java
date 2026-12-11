package dev.player.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.widget.RemoteViews;

import dev.player.R;
import dev.player.library.ArtLoader;
import dev.player.library.Song;
import dev.player.playback.Player;

/**
 * Keeps every placed widget in step with the player: listens for track and play-state changes
 * (once per app process) and pushes new RemoteViews.
 */
public final class WidgetUpdater implements Player.Listener {
    private static final int ART_PX = 168;
    private static WidgetUpdater instance;

    private final Context app;
    private Song artFor;
    private Bitmap art;

    private WidgetUpdater(Context c) { app = c.getApplicationContext(); }

    /** Starts listening to the player (safe to call many times). */
    public static synchronized void attach(Context c) {
        if (instance != null) return;
        instance = new WidgetUpdater(c);
        Player.init(c.getApplicationContext()).addListener(instance);
    }

    /** Redraws all widgets now. */
    public static void pushNow(Context c) {
        attach(c);
        instance.push();
    }

    @Override public void onTrackChanged(Song song, int direction) { push(); }

    @Override public void onPlayStateChanged(boolean playing) { push(); }

    private void push() {
        AppWidgetManager m = AppWidgetManager.getInstance(app);
        if (m == null) return;
        int[] row = m.getAppWidgetIds(new ComponentName(app, WidgetProvider.class));
        int[] sq = m.getAppWidgetIds(new ComponentName(app, WidgetProvider2x2.class));
        if (row.length == 0 && sq.length == 0) return;
        Player p = Player.get();
        Song s = p.getCurrent();
        if (s != artFor) {
            artFor = s;
            art = null;
            if (s != null) {
                ArtLoader.get(app).load(s, ART_PX, b -> {
                    if (s != artFor) return;
                    art = b == null ? null : rounded(b, ART_PX * 14f / 48f);
                    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                    h.post(this::push);
                });
            }
        }
        if (row.length > 0) m.updateAppWidget(row, views(R.layout.widget_4x1, s, p.isPlaying()));
        if (sq.length > 0) m.updateAppWidget(sq, views(R.layout.widget_2x2, s, p.isPlaying()));
    }

    private RemoteViews views(int layout, Song s, boolean playing) {
        RemoteViews v = new RemoteViews(app.getPackageName(), layout);
        v.setTextViewText(R.id.w_title, s == null ? "Player" : s.title);
        v.setTextViewText(R.id.w_artist, s == null ? "Tap to open" : s.artist);
        if (art != null && s == artFor) v.setImageViewBitmap(R.id.w_art, art);
        else v.setImageViewResource(R.id.w_art, R.drawable.widget_art_empty);
        v.setImageViewResource(R.id.w_play, playing ? R.drawable.ic_pause_dark : R.drawable.ic_play_dark);
        v.setContentDescription(R.id.w_play, playing ? "Pause" : "Play");
        v.setOnClickPendingIntent(R.id.w_root, openApp());
        v.setOnClickPendingIntent(R.id.w_prev, action(WidgetProvider.ACTION_PREV, 11));
        v.setOnClickPendingIntent(R.id.w_play, action(WidgetProvider.ACTION_TOGGLE, 12));
        v.setOnClickPendingIntent(R.id.w_next, action(WidgetProvider.ACTION_NEXT, 13));
        return v;
    }

    private PendingIntent action(String a, int code) {
        Intent i = new Intent(app, WidgetProvider.class).setAction(a);
        return PendingIntent.getBroadcast(app, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent openApp() {
        Intent i = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
        if (i == null) i = new Intent();
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(app, 10, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Rounded copy of the art (RemoteViews cannot clip on Android 11). */
    private static Bitmap rounded(Bitmap src, float radius) {
        int n = ART_PX;
        Bitmap out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        BitmapShader sh = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        float sc = Math.max(n / (float) src.getWidth(), n / (float) src.getHeight());
        android.graphics.Matrix mx = new android.graphics.Matrix();
        mx.setScale(sc, sc);
        mx.postTranslate((n - src.getWidth() * sc) / 2f, (n - src.getHeight() * sc) / 2f);
        sh.setLocalMatrix(mx);
        p.setShader(sh);
        c.drawRoundRect(new RectF(0, 0, n, n), radius, radius, p);
        return out;
    }
}
