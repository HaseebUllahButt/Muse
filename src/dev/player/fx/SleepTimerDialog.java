package dev.player.fx;

import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import dev.player.Prefs;
import dev.player.ui.Icons;
import dev.player.ui.Ui;

/**
 * The sleep timer dialog: a live countdown with "+5 min" and "Turn off" while it runs, quick
 * choices (5 min to 1.5 hours), a custom time, "after this song", and the fade-out switch.
 */
public final class SleepTimerDialog {
    private SleepTimerDialog() {}

    private static final int[] MINUTES = {5, 10, 15, 30, 45, 60, 90};

    /** Shows the dialog. */
    public static void show(Context c) {
        Ui.init(c);
        SleepTimer timer = SleepTimer.get(c);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        Dialog[] d = new Dialog[1];

        // title
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView moon = new ImageView(c);
        moon.setImageDrawable(Icons.make(c, Icons.SLEEP, FxStyle.ACCENT, 22));
        head.addView(moon, new LinearLayout.LayoutParams(Ui.dpi(24), Ui.dpi(24)));
        TextView title = FxDialog.title(c, "Sleep timer");
        title.setPadding(Ui.dpi(12), 0, 0, 0);
        head.addView(title);
        box.addView(head);

        // running: countdown + actions
        LinearLayout running = new LinearLayout(c);
        running.setOrientation(LinearLayout.VERTICAL);
        running.setGravity(Gravity.CENTER_HORIZONTAL);
        running.setBackground(FxStyle.round(FxStyle.CARD_HI, 20));
        running.setPadding(Ui.dpi(16), Ui.dpi(16), Ui.dpi(16), Ui.dpi(12));
        TextView count = FxStyle.text(c, 44, Ui.TEXT_PRIMARY, false);
        count.setGravity(Gravity.CENTER);
        count.setFontFeatureSettings("tnum");
        running.addView(count);
        TextView countSub = FxStyle.text(c, 13, Ui.TEXT_META, false);
        countSub.setPadding(0, Ui.dpi(8), 0, Ui.dpi(6));
        running.addView(countSub);
        LinearLayout runBtns = new LinearLayout(c);
        runBtns.setGravity(Gravity.CENTER);
        TextView plus5 = FxDialog.button(c, "+5 min", Ui.TEXT_PRIMARY);
        TextView off = FxDialog.button(c, "Turn off", FxStyle.DANGER);
        runBtns.addView(plus5);
        runBtns.addView(off);
        running.addView(runBtns);
        box.addView(running, lp(16, 0));

        // choices
        TextView label = FxStyle.text(c, 12, Ui.TEXT_META, true);
        label.setText("STOP MUSIC IN");
        label.setLetterSpacing(0.08f);
        box.addView(label, lp(20, 10));
        GridLayout grid = new GridLayout(c);
        grid.setColumnCount(4);
        for (int m : MINUTES) grid.addView(choice(c, m < 60 ? m + " min" : (m == 60 ? "1 hour" : "1.5 hours"),
                v -> { timer.start(m * 60_000L); started(c, m); d[0].dismiss(); }), cell());
        TextView customBtn = choice(c, "Custom", null);
        grid.addView(customBtn, cell());
        LinearLayout.LayoutParams glp = lp(0, 0);
        glp.leftMargin = glp.rightMargin = -Ui.dpi(3);
        box.addView(grid, glp);

        // custom time
        LinearLayout custom = new LinearLayout(c);
        custom.setGravity(Gravity.CENTER_VERTICAL);
        custom.setBackground(FxStyle.round(FxStyle.CARD_HI, 20));
        custom.setPadding(Ui.dpi(8), Ui.dpi(6), Ui.dpi(8), Ui.dpi(6));
        custom.setVisibility(View.GONE);
        int[] minutes = {20};
        TextView minus = stepper(c, "−");
        TextView value = FxStyle.text(c, 20, Ui.TEXT_PRIMARY, true);
        value.setGravity(Gravity.CENTER);
        TextView plus = stepper(c, "+");
        TextView go = FxDialog.button(c, "Start", FxStyle.ACCENT);
        Runnable showValue = () -> value.setText(minutes[0] + " min");
        showValue.run();
        minus.setOnClickListener(v -> { minutes[0] = Math.max(1, minutes[0] - (minutes[0] > 15 ? 5 : 1)); showValue.run(); });
        plus.setOnClickListener(v -> { minutes[0] = Math.min(600, minutes[0] + (minutes[0] >= 15 ? 5 : 1)); showValue.run(); });
        minus.setOnLongClickListener(v -> { minutes[0] = 1; showValue.run(); return true; });
        plus.setOnLongClickListener(v -> { minutes[0] = Math.min(600, minutes[0] + 30); showValue.run(); return true; });
        go.setOnClickListener(v -> { timer.start(minutes[0] * 60_000L); started(c, minutes[0]); d[0].dismiss(); });
        custom.addView(minus, new LinearLayout.LayoutParams(Ui.dpi(44), Ui.dpi(44)));
        custom.addView(value, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        custom.addView(plus, new LinearLayout.LayoutParams(Ui.dpi(44), Ui.dpi(44)));
        custom.addView(go);
        box.addView(custom, lp(8, 0));
        customBtn.setOnClickListener(v -> {
            boolean show = custom.getVisibility() != View.VISIBLE;
            custom.setVisibility(show ? View.VISIBLE : View.GONE);
            FxStyle.setChipSelected(customBtn, show);
        });

        TextView after = choice(c, "After this song", v -> {
            timer.startAfterSong();
            Toast.makeText(c, "Music stops after this song", Toast.LENGTH_SHORT).show();
            d[0].dismiss();
        });
        box.addView(after, lp(8, 0));

        // fade switch
        LinearLayout fade = new LinearLayout(c);
        fade.setGravity(Gravity.CENTER_VERTICAL);
        fade.setPadding(Ui.dpi(4), 0, 0, 0);
        fade.setMinimumHeight(Ui.dpi(52));
        TextView ft = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, false);
        ft.setText("Fade out over the last 30 s");
        fade.addView(ft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FxSwitch sw = new FxSwitch(c);
        sw.setChecked(Prefs.bool(c, Prefs.SLEEP_FADE, true), false);
        sw.setListener((s, on) -> Prefs.get(c).edit().putBoolean(Prefs.SLEEP_FADE, on).apply());
        fade.addView(sw);
        fade.setOnClickListener(v -> sw.performClick());
        box.addView(fade, lp(8, 0));

        TextView close = FxDialog.button(c, "Close", Ui.TEXT_SECONDARY);
        box.addView(FxDialog.buttons(c, close));

        // live state
        Runnable refresh = () -> {
            boolean on = timer.isActive();
            running.setVisibility(on ? View.VISIBLE : View.GONE);
            label.setText(on ? "CHANGE TO" : "STOP MUSIC IN");
            if (!on) return;
            count.setText(timer.remainingText());
            countSub.setText(timer.isAfterSong() ? "left in this song, then music stops" : "until music stops");
            plus5.setVisibility(timer.isAfterSong() ? View.GONE : View.VISIBLE);
        };
        SleepTimer.Listener l = refresh::run;
        plus5.setOnClickListener(v -> timer.extend(5 * 60_000L));
        off.setOnClickListener(v -> {
            timer.cancel();
            Toast.makeText(c, "Sleep timer off", Toast.LENGTH_SHORT).show();
        });
        refresh.run();
        timer.addListener(l);

        d[0] = FxDialog.card(c, box);
        close.setOnClickListener(v -> d[0].dismiss());
        d[0].setOnDismissListener(x -> timer.removeListener(l));
        d[0].show();
    }

    private static void started(Context c, int minutes) {
        String t = minutes < 60 ? minutes + " min"
                : (minutes % 60 == 0 ? (minutes / 60) + (minutes == 60 ? " hour" : " hours")
                : (minutes / 60) + " h " + (minutes % 60) + " min");
        Toast.makeText(c, "Music stops in " + t, Toast.LENGTH_SHORT).show();
    }

    private static TextView choice(Context c, String text, View.OnClickListener click) {
        TextView t = FxStyle.chip(c, text);
        t.setPadding(Ui.dpi(4), 0, Ui.dpi(4), 0);
        t.setMinHeight(Ui.dpi(44));
        t.setBackground(FxStyle.pressable(FxStyle.round(FxStyle.CHIP, 14), 14));
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    private static TextView stepper(Context c, String s) {
        TextView t = FxStyle.text(c, 22, Ui.TEXT_PRIMARY, false);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setBackground(FxStyle.pressable(FxStyle.round(FxStyle.CHIP, 22), 22));
        return t;
    }

    private static GridLayout.LayoutParams cell() {
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f));
        p.width = 0;
        p.height = Ui.dpi(44);
        p.setMargins(Ui.dpi(3), Ui.dpi(3), Ui.dpi(3), Ui.dpi(3));
        return p;
    }

    private static LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dpi(top);
        p.bottomMargin = Ui.dpi(bottom);
        return p;
    }
}
