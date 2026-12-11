package dev.player.widget;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;

import dev.player.library.Library;
import dev.player.playback.Player;

/**
 * Home screen widget, one row (4x1): art, title, artist and previous / play / next.
 * Buttons send a broadcast back here; we call Player, which also starts the playback service.
 */
public class WidgetProvider extends AppWidgetProvider {
    static final String ACTION_PREV = "dev.player.widget.PREV", ACTION_TOGGLE = "dev.player.widget.TOGGLE",
            ACTION_NEXT = "dev.player.widget.NEXT";
    /** How long a button press waits for the last session to load after a cold start. */
    private static final long WAIT_MS = 8000;

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        WidgetUpdater.attach(c);
        WidgetUpdater.pushNow(c);
    }

    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (ACTION_PREV.equals(a) || ACTION_TOGGLE.equals(a) || ACTION_NEXT.equals(a)) {
            Player p = Player.init(c.getApplicationContext());
            WidgetUpdater.attach(c);
            if (p.getCurrent() != null) { run(p, a); return; }
            // Cold start: the last session restores after the library loads. Wait for it, then act.
            PendingResult pending = goAsync();
            Library lib = Library.get();
            Runnable[] once = new Runnable[1];
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            Runnable finish = () -> {
                lib.removeListener(once[0]);
                if (p.getCurrent() != null) run(p, a);
                WidgetUpdater.pushNow(c);
                try { pending.finish(); } catch (IllegalStateException ignored) { }
            };
            once[0] = () -> { h.removeCallbacksAndMessages(null); h.post(finish); };
            lib.addListener(once[0]);
            if (Library.hasPermission(c)) lib.load(c.getApplicationContext(), null);
            h.postDelayed(finish, WAIT_MS);
            return;
        }
        super.onReceive(c, i);
    }

    private static void run(Player p, String a) {
        if (ACTION_PREV.equals(a)) p.prev();
        else if (ACTION_NEXT.equals(a)) p.next();
        else p.toggle();
    }
}
