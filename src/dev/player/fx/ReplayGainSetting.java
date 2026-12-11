package dev.player.fx;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.player.Prefs;
import dev.player.ui.Ui;

/**
 * The settings row for ReplayGain: one compact choice (Off, Track, Album) plus the preamp for files
 * without ReplayGain tags, in a small dialog. Saves to Prefs.REPLAY_GAIN and Prefs.REPLAY_GAIN_PREAMP;
 * the player picks the change up at once.
 */
public final class ReplayGainSetting {
    private ReplayGainSetting() {}

    private static final String[] MODES = {"Off", "Track", "Album"};

    /** A settings-style row ("ReplayGain", summary, value on the right). Add it to a settings card. */
    public static View row(Context c) {
        Ui.init(c);
        SharedPreferences prefs = Prefs.get(c);
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(Ui.dpi(64));
        r.setPadding(Ui.dpi(20), Ui.dpi(12), Ui.dpi(16), Ui.dpi(12));
        r.setBackground(Ui.ripple(0, 0));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(c);
        t.setText("ReplayGain");
        t.setTextColor(Ui.TEXT_PRIMARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        col.addView(t);
        TextView sum = new TextView(c);
        sum.setTextColor(Ui.TEXT_SECONDARY);
        sum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sum.setPadding(0, Ui.dpi(2), 0, 0);
        col.addView(sum);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = new TextView(c);
        value.setTextColor(Ui.TEXT_PRIMARY);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setBackground(Ui.rounded(Ui.SURFACE_LIGHT, Ui.R_SMALL_LABEL));
        value.setPadding(Ui.dpi(10), Ui.dpi(4), Ui.dpi(10), Ui.dpi(4));
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vl.leftMargin = Ui.dpi(12);
        r.addView(value, vl);
        Runnable fill = () -> {
            int m = mode(prefs);
            value.setText(MODES[m]);
            sum.setText(m == 0 ? "Same loudness for every song"
                    : "Files without tags: " + FxStyle.db(prefs.getFloat(Prefs.REPLAY_GAIN_PREAMP, 0f)) + " dB");
        };
        fill.run();
        r.setContentDescription("ReplayGain");
        r.setOnClickListener(v -> show(c, fill));
        return r;
    }

    private static int mode(SharedPreferences p) { return Math.max(0, Math.min(2, p.getInt(Prefs.REPLAY_GAIN, 0))); }

    private static void show(Context c, Runnable changed) {
        SharedPreferences prefs = Prefs.get(c);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(FxDialog.title(c, "ReplayGain"));
        TextView sub = FxStyle.text(c, 13, Ui.TEXT_META, false);
        sub.setText("Evens out loudness using the gain saved in your files. Album keeps the levels inside an album.");
        sub.setLineSpacing(Ui.dp(3), 1f);
        sub.setPadding(0, Ui.dpi(8), 0, Ui.dpi(14));
        box.addView(sub);

        LinearLayout chips = new LinearLayout(c);
        TextView[] cs = new TextView[MODES.length];
        FxSlider pre = new FxSlider(c, "Files without tags", -15f, 6f, 0f, 0.35f, 0.5f, v -> FxStyle.db(v) + " dB");
        Runnable sync = () -> {
            int m = mode(prefs);
            for (int i = 0; i < cs.length; i++) FxStyle.setChipSelected(cs[i], i == m);
            pre.setOn(m != 0);
            pre.setValue(prefs.getFloat(Prefs.REPLAY_GAIN_PREAMP, 0f));
            changed.run();
        };
        for (int i = 0; i < MODES.length; i++) {
            int m = i;
            cs[i] = FxStyle.chip(c, MODES[i]);
            cs[i].setOnClickListener(v -> { prefs.edit().putInt(Prefs.REPLAY_GAIN, m).apply(); sync.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dpi(38), 1f);
            if (i > 0) lp.leftMargin = Ui.dpi(8);
            chips.addView(cs[i], lp);
        }
        box.addView(chips);
        pre.setListener(new FxSlider.Listener() {
            @Override public void onSlider(float db) { prefs.edit().putFloat(Prefs.REPLAY_GAIN_PREAMP, db).apply(); changed.run(); }
            @Override public void onSliderReset() { prefs.edit().putFloat(Prefs.REPLAY_GAIN_PREAMP, 0f).apply(); sync.run(); }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(60));
        plp.topMargin = Ui.dpi(12);
        plp.leftMargin = plp.rightMargin = -Ui.dpi(14);
        box.addView(pre, plp);
        sync.run();

        TextView done = FxDialog.button(c, "Done", FxStyle.ACCENT);
        box.addView(FxDialog.buttons(c, done));
        Dialog d = FxDialog.card(c, box);
        done.setOnClickListener(v -> d.dismiss());
        d.show();
    }
}
