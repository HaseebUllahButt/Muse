package dev.player.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntFunction;

import dev.player.Prefs;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.playback.Player;
import dev.player.ui.Ease;
import dev.player.ui.HintToast;
import dev.player.ui.Icons;
import dev.player.ui.PanelFrame;
import dev.player.ui.Ui;

/**
 * The settings page: grouped cards (Playback, Audio, Lyrics, Library, Look, About) with switches,
 * sliders and choices for every key in {@link Prefs}. Changes save at once. Library filters
 * (shortest song, hidden folders) trigger one rescan when the page closes.
 */
public class SettingsScreen extends PanelFrame {
    private static final int[] SPEEDS_X100 = {50, 75, 90, 100, 110, 125, 150, 175, 200};

    private final SharedPreferences prefs;
    private final HintToast hint;
    private boolean libraryDirty;
    private LinearLayout foldersBlock;
    private final SharedPreferences.OnSharedPreferenceChangeListener folderListener = (p, k) -> {
        if (Prefs.MUSIC_FOLDERS.equals(k) && foldersBlock != null) fillMusicFolders();
    };

    public SettingsScreen(Context c, Runnable onClose) {
        super(c, "Settings", onClose);
        prefs = Prefs.get(c);
        LinearLayout b = body();

        section(b, "Playback");
        LinearLayout card = card(b);
        sliderRow(card, "Crossfade", null,
                Prefs.CROSSFADE_MS, 0, 24, 0, v -> v * 500, ms -> ms / 500,
                v -> v == 0 ? "Off" : String.format(Locale.ROOT, "%.1f s", v / 2f));
        sep(card);
        switchRow(card, "Gapless playback", null, Prefs.GAPLESS, true);
        sep(card);
        speedRow(card);
        sep(card);
        choiceRow(card, "Volume levelling", "Uses ReplayGain tags", Prefs.REPLAY_GAIN, 0,
                new String[] {"Off", "Track", "Album"});

        section(b, "Library");
        card = card(b);
        foldersBlock = new LinearLayout(c);
        foldersBlock.setOrientation(LinearLayout.VERTICAL);
        card.addView(foldersBlock);
        fillMusicFolders();
        sep(card);
        sliderRow(card, "Skip short files", "Hides voice notes and ringtones",
                Prefs.MIN_SONG_MS, 30000, 24, 0, v -> v * 5000, ms -> ms / 5000,
                v -> v == 0 ? "Off" : (v * 5) + " s");
        sep(card);
        foldersRow(card);
        sep(card);
        actionRow(card, Icons.REFRESH, "Rescan library", null, this::rescan);

        section(b, "Player");
        card = card(b);
        switchRow(card, "More player buttons", "Rewind, fast-forward and category around play",
                Prefs.EXTRA_BUTTONS, false);
        sep(card);
        switchRow(card, "Keep screen on", "While the player is open", Prefs.KEEP_SCREEN_ON, false);

        // Rare options stay folded away.
        section(b, "More");
        card = card(b);
        LinearLayout more = new LinearLayout(c);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setVisibility(GONE);
        expandRow(card, "More options", "Fades, headset, lyrics, layout", more);
        card.addView(more);
        sep(more);
        switchRow(more, "Fade on play and pause", null, Prefs.FADE_ON_PAUSE, true);
        sep(more);
        switchRow(more, "Resume with headphones", "Play when headphones connect", Prefs.RESUME_ON_HEADSET, false);
        sep(more);
        switchRow(more, "Headset button presses", "Twice for next, three times for previous", Prefs.HEADSET_MULTI_PRESS, true);
        sep(more);
        switchRow(more, "Sleep timer fade", "Fade out over the last 30 seconds", Prefs.SLEEP_FADE, true);
        sep(more);
        switchRow(more, "Find lyrics online", "Look up missing lyrics on LRCLIB", Prefs.LYRICS_ONLINE, true);
        sep(more);
        switchRow(more, "Albums as a grid", null, Prefs.ALBUM_GRID, true);
        sep(more);
        testModeRow(more);

        LinearLayout about = new LinearLayout(c);
        about.setPadding(0, Ui.dpi(12), 0, 0);
        b.addView(about);
        aboutRow(about);

        hint = new HintToast(c);
        LayoutParams hl = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hl.bottomMargin = Ui.dpi(48);
        addView(hint, hl);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        prefs.registerOnSharedPreferenceChangeListener(folderListener);
        fillMusicFolders();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        prefs.unregisterOnSharedPreferenceChangeListener(folderListener);
        if (libraryDirty && Library.hasPermission(getContext())) {
            libraryDirty = false;
            Library.get().reload(getContext().getApplicationContext(), null);
        }
    }

    // ---------------- building blocks ----------------

    private void section(LinearLayout parent, String name) {
        TextView t = new TextView(getContext());
        t.setText(name.toUpperCase(Locale.ROOT));
        t.setTextColor(Ui.TEXT_META);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dpi(20), Ui.dpi(20), Ui.dpi(20), Ui.dpi(8));
        parent.addView(t);
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(getContext());
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.rounded(Ui.NAV_CARD, Ui.R_PILL));
        c.setClipToOutline(true);
        parent.addView(c, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return c;
    }

    private void sep(LinearLayout card) {
        View v = new View(getContext());
        v.setBackgroundColor(Ui.SEPARATOR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dpi(0.75f)));
        lp.leftMargin = Ui.dpi(20);
        lp.rightMargin = Ui.dpi(20);
        card.addView(v, lp);
    }

    private LinearLayout textBlock(String title, String summary) {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(getContext());
        t.setText(title);
        t.setTextColor(Ui.TEXT_PRIMARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        col.addView(t);
        if (summary != null) {
            TextView s = new TextView(getContext());
            s.setText(summary);
            s.setTextColor(Ui.TEXT_SECONDARY);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            s.setPadding(0, Ui.dpi(2), 0, 0);
            col.addView(s);
        }
        return col;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(Ui.dpi(64));
        r.setPadding(Ui.dpi(20), Ui.dpi(12), Ui.dpi(16), Ui.dpi(12));
        return r;
    }

    private Switch makeSwitch() {
        Switch s = new Switch(getContext());
        // Our own flat switch: white track with a black knob when on, dark track and grey knob when off.
        s.setThumbDrawable(switchPart(0xFF000000, 0xFF8A8A8A, 22, true));
        s.setTrackDrawable(switchPart(0xFFFFFFFF, 0xFF3A3A3A, 22, false));
        s.setSwitchMinWidth(Ui.dpi(42));
        s.setShowText(false);
        s.setBackground(null);
        s.setClickable(false);
        s.setFocusable(false);
        s.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return s;
    }

    private static android.graphics.drawable.Drawable switchPart(int on, int off, int sizeDp, boolean knob) {
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
        d.addState(new int[] {android.R.attr.state_checked}, part(on, sizeDp, knob));
        d.addState(new int[] {}, part(off, sizeDp, knob));
        d.setEnterFadeDuration(150);
        d.setExitFadeDuration(150);
        return d;
    }

    private static android.graphics.drawable.GradientDrawable pill(int color, int sizeDp, boolean knob) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Ui.dp(sizeDp));
        g.setSize(Ui.dpi(sizeDp), Ui.dpi(sizeDp));
        return g;
    }

    private static android.graphics.drawable.Drawable part(int color, int sizeDp, boolean knob) {
        if (!knob) return pill(color, sizeDp, false);
        return new android.graphics.drawable.InsetDrawable(pill(color, sizeDp - 6, true), Ui.dpi(3));
    }

    private View switchRow(LinearLayout card, String title, String summary, String key, boolean def) {
        LinearLayout r = row();
        r.setBackground(Ui.ripple(0, 0));
        r.addView(textBlock(title, summary), new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        Switch s = makeSwitch();
        s.setChecked(prefs.getBoolean(key, def));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sl.leftMargin = Ui.dpi(12);
        r.addView(s, sl);
        r.setClickable(true);
        r.setOnClickListener(v -> {
            boolean on = !s.isChecked();
            s.setChecked(on);
            prefs.edit().putBoolean(key, on).apply();
        });
        r.setContentDescription(title);
        r.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCheckable(true);
                info.setChecked(s.isChecked());
            }
        });
        card.addView(r);
        return r;
    }

    /**
     * A slider. Stored value = toStored(step); label(step) is shown on the right.
     */
    private View sliderRow(LinearLayout card, String title, String summary, String key, int def, int maxStep, int minStep,
                           IntFunction<Integer> toStored, IntFunction<Integer> toStep, IntFunction<String> label) {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dpi(20), Ui.dpi(14), Ui.dpi(20), Ui.dpi(8));
        LinearLayout top = new LinearLayout(getContext());
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(textBlock(title, summary), new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView value = valuePill();
        top.addView(value);
        col.addView(top);
        SeekBar bar = makeSeekBar(maxStep - minStep);
        int step = Math.max(minStep, Math.min(maxStep, toStep.apply(prefs.getInt(key, def))));
        bar.setProgress(step - minStep);
        value.setText(label.apply(step));
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                value.setText(label.apply(p + minStep));
                if (user) s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putInt(key, toStored.apply(s.getProgress() + minStep)).apply();
                if (Prefs.MIN_SONG_MS.equals(key)) libraryDirty = true;
            }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(40));
        bl.topMargin = Ui.dpi(4);
        col.addView(bar, bl);
        card.addView(col);
        return col;
    }

    private void speedRow(LinearLayout card) {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dpi(20), Ui.dpi(14), Ui.dpi(20), Ui.dpi(8));
        LinearLayout top = new LinearLayout(getContext());
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(textBlock("Playback speed", "Faster or slower, same pitch where the phone allows"),
                new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView value = valuePill();
        top.addView(value);
        col.addView(top);
        SeekBar bar = makeSeekBar(SPEEDS_X100.length - 1);
        float cur = prefs.getFloat(Prefs.SPEED, 1f);
        int best = 3;
        for (int i = 0; i < SPEEDS_X100.length; i++) {
            if (Math.abs(SPEEDS_X100[i] / 100f - cur) < Math.abs(SPEEDS_X100[best] / 100f - cur)) best = i;
        }
        bar.setProgress(best);
        value.setText(speedLabel(best));
        bar.setContentDescription("Playback speed");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                value.setText(speedLabel(p));
                if (user) s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putFloat(Prefs.SPEED, SPEEDS_X100[s.getProgress()] / 100f).apply();
            }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(40));
        bl.topMargin = Ui.dpi(4);
        col.addView(bar, bl);
        card.addView(col);
    }

    private static String speedLabel(int i) {
        int v = SPEEDS_X100[i];
        if (v == 100) return "Normal";
        return (v % 100 == 0 ? String.valueOf(v / 100) : v % 10 == 0 ? String.format(Locale.ROOT, "%.1f", v / 100f)
                : String.format(Locale.ROOT, "%.2f", v / 100f)) + "×";
    }

    private TextView valuePill() {
        TextView v = new TextView(getContext());
        v.setTextColor(Ui.TEXT_PRIMARY);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setFontFeatureSettings("tnum");
        v.setBackground(Ui.rounded(Ui.SURFACE_LIGHT, Ui.R_SMALL_LABEL));
        v.setPadding(Ui.dpi(10), Ui.dpi(4), Ui.dpi(10), Ui.dpi(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dpi(12);
        v.setLayoutParams(lp);
        return v;
    }

    private SeekBar makeSeekBar(int max) {
        SeekBar bar = new SeekBar(getContext());
        bar.setMax(max);
        bar.setProgressTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF555555));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setSplitTrack(false);
        bar.setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        return bar;
    }

    /** Segmented choice (e.g. Off | Track | Album); stores the index. */
    private void choiceRow(LinearLayout card, String title, String summary, String key, int def, String[] options) {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dpi(20), Ui.dpi(14), Ui.dpi(20), Ui.dpi(16));
        col.addView(textBlock(title, summary));
        LinearLayout seg = new LinearLayout(getContext());
        seg.setBackground(Ui.rounded(Ui.SURFACE, Ui.R_PILL));
        seg.setPadding(Ui.dpi(4), Ui.dpi(4), Ui.dpi(4), Ui.dpi(4));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(44));
        sl.topMargin = Ui.dpi(12);
        col.addView(seg, sl);
        TextView[] items = new TextView[options.length];
        int cur = Math.max(0, Math.min(options.length - 1, prefs.getInt(key, def)));
        for (int i = 0; i < options.length; i++) {
            TextView t = new TextView(getContext());
            t.setText(options[i]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            final int idx = i;
            t.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                prefs.edit().putInt(key, idx).apply();
                styleSegments(items, idx);
            });
            items[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }
        styleSegments(items, cur);
        card.addView(col);
    }

    private static void styleSegments(TextView[] items, int sel) {
        for (int i = 0; i < items.length; i++) {
            boolean on = i == sel;
            items[i].setTextColor(on ? 0xFF000000 : Ui.TEXT_SECONDARY);
            items[i].setBackground(on ? Ui.rounded(0xFFFFFFFF, Ui.R_PILL - 4) : Ui.ripple(0, Ui.R_PILL - 4));
            items[i].setSelected(on);
        }
    }

    private View actionRow(LinearLayout card, int icon, String title, String summary, Runnable action) {
        LinearLayout r = row();
        r.setBackground(Ui.ripple(0, 0));
        ImageView iv = new ImageView(getContext());
        iv.setImageDrawable(Icons.make(getContext(), icon, Ui.TEXT_PRIMARY, 22));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dpi(22), Ui.dpi(22));
        il.rightMargin = Ui.dpi(16);
        r.addView(iv, il);
        r.addView(textBlock(title, summary), new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        ImageView ch = new ImageView(getContext());
        ch.setImageDrawable(Icons.make(getContext(), Icons.CHEVRON, Ui.TEXT_META, 18));
        r.addView(ch, new LinearLayout.LayoutParams(Ui.dpi(18), Ui.dpi(18)));
        r.setOnClickListener(v -> action.run());
        card.addView(r);
        return r;
    }

    /** "Music folders": the chosen folders, each with a remove button, then "Add folder". */
    private void fillMusicFolders() {
        LinearLayout box = foldersBlock;
        box.removeAllViews();
        LinearLayout head = row();
        head.setMinimumHeight(Ui.dpi(56));
        head.setPadding(Ui.dpi(20), Ui.dpi(14), Ui.dpi(16), Ui.dpi(4));
        head.addView(textBlock("Music folders", "Only songs in these folders show up"),
                new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        box.addView(head);
        TreeSet<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        set.addAll(prefs.getStringSet(Prefs.MUSIC_FOLDERS, new HashSet<>()));
        for (String path : set) {
            LinearLayout r = row();
            r.setMinimumHeight(Ui.dpi(52));
            r.setPadding(Ui.dpi(20), Ui.dpi(6), Ui.dpi(8), Ui.dpi(6));
            ImageView iv = new ImageView(getContext());
            iv.setImageDrawable(Icons.make(getContext(), Icons.FOLDER, Ui.TEXT_SECONDARY, 20));
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dpi(20), Ui.dpi(20));
            il.rightMargin = Ui.dpi(14);
            r.addView(iv, il);
            TextView t = new TextView(getContext());
            t.setText(path.replaceFirst("^/storage/emulated/0", "Phone"));
            t.setTextColor(Ui.TEXT_PRIMARY);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.START);
            r.addView(t, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            ImageView x = new ImageView(getContext());
            x.setImageDrawable(Icons.make(getContext(), Icons.CLOSE, Ui.TEXT_SECONDARY, 18));
            x.setScaleType(ImageView.ScaleType.CENTER);
            x.setBackground(Ui.ripple(0, 20));
            x.setContentDescription("Remove " + path);
            x.setOnClickListener(v -> {
                Set<String> now = new HashSet<>(prefs.getStringSet(Prefs.MUSIC_FOLDERS, new HashSet<>()));
                now.remove(path);
                prefs.edit().putStringSet(Prefs.MUSIC_FOLDERS, now).apply();
                libraryDirty = true;
                hint.show("Folder removed", Icons.FOLDER);
            });
            r.addView(x, new LinearLayout.LayoutParams(Ui.dpi(40), Ui.dpi(40)));
            box.addView(r);
        }
        LinearLayout add = row();
        add.setMinimumHeight(Ui.dpi(52));
        add.setPadding(Ui.dpi(20), Ui.dpi(6), Ui.dpi(16), Ui.dpi(10));
        add.setBackground(Ui.ripple(0, 0));
        TextView at = new TextView(getContext());
        at.setText(set.isEmpty() ? "Choose music folder" : "Add folder");
        at.setTextColor(Ui.TEXT_PRIMARY);
        at.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        at.setTypeface(Typeface.DEFAULT_BOLD);
        at.setCompoundDrawablesRelative(Icons.make(getContext(), Icons.FOLDER, Ui.TEXT_PRIMARY, 20), null, null, null);
        at.setCompoundDrawablePadding(Ui.dpi(14));
        add.addView(at);
        add.setOnClickListener(v -> {
            if (getContext() instanceof dev.player.MainActivity) ((dev.player.MainActivity) getContext()).pickMusicFolder();
        });
        box.addView(add);
    }

    /** A row with a chevron that unfolds the given view. */
    private void expandRow(LinearLayout card, String title, String summary, View target) {
        LinearLayout r = row();
        r.setBackground(Ui.ripple(0, 0));
        r.addView(textBlock(title, summary), new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        ImageView ch = new ImageView(getContext());
        ch.setImageDrawable(Icons.make(getContext(), Icons.CHEVRON, Ui.TEXT_META, 18));
        ch.setRotation(90);
        r.addView(ch, new LinearLayout.LayoutParams(Ui.dpi(18), Ui.dpi(18)));
        r.setOnClickListener(v -> {
            boolean open = target.getVisibility() != VISIBLE;
            ch.animate().rotation(open ? 270 : 90).setDuration(250).setInterpolator(Ease.DECEL2).start();
            target.setVisibility(open ? VISIBLE : GONE);
        });
        card.addView(r);
    }

    /** "Hidden folders": a row that unfolds into one switch per folder. */
    private void foldersRow(LinearLayout card) {
        LinearLayout r = row();
        r.setBackground(Ui.ripple(0, 0));
        TextView count = valuePill();
        LinearLayout text = textBlock("Hidden folders", null);
        r.addView(text, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        r.addView(count);
        ImageView ch = new ImageView(getContext());
        ch.setImageDrawable(Icons.make(getContext(), Icons.CHEVRON, Ui.TEXT_META, 18));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dpi(18), Ui.dpi(18));
        cl.leftMargin = Ui.dpi(8);
        r.addView(ch, cl);
        card.addView(r);

        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        list.setVisibility(GONE);
        card.addView(list);
        Runnable updateCount = () -> {
            int n = prefs.getStringSet(Prefs.EXCLUDED_FOLDERS, new HashSet<>()).size();
            count.setText(n == 0 ? "None" : String.valueOf(n));
        };
        updateCount.run();
        r.setOnClickListener(v -> {
            boolean open = list.getVisibility() != VISIBLE;
            ch.animate().rotation(open ? 90 : 0).setDuration(250).setInterpolator(Ease.DECEL2).start();
            if (open) fillFolders(list, updateCount);
            list.setVisibility(open ? VISIBLE : GONE);
        });
    }

    private void fillFolders(LinearLayout list, Runnable updateCount) {
        list.removeAllViews();
        Set<String> hidden = new HashSet<>(prefs.getStringSet(Prefs.EXCLUDED_FOLDERS, new HashSet<>()));
        TreeSet<String> all = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        List<Folder> folders = new ArrayList<>(Library.get().folders());
        for (Folder f : folders) all.add(f.path);
        all.addAll(hidden);
        if (all.isEmpty()) {
            TextView t = new TextView(getContext());
            t.setText("No folders yet. Rescan the library first.");
            t.setTextColor(Ui.TEXT_SECONDARY);
            t.setPadding(Ui.dpi(20), Ui.dpi(4), Ui.dpi(20), Ui.dpi(16));
            list.addView(t);
            return;
        }
        for (String path : all) {
            LinearLayout r = row();
            r.setMinimumHeight(Ui.dpi(56));
            r.setPadding(Ui.dpi(20), Ui.dpi(8), Ui.dpi(16), Ui.dpi(8));
            r.setBackground(Ui.ripple(0, 0));
            ImageView iv = new ImageView(getContext());
            iv.setImageDrawable(Icons.make(getContext(), Icons.FOLDER, Ui.TEXT_SECONDARY, 20));
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dpi(20), Ui.dpi(20));
            il.rightMargin = Ui.dpi(14);
            r.addView(iv, il);
            String name = path.substring(path.lastIndexOf('/') + 1);
            LinearLayout tb = textBlock(name.isEmpty() ? path : name, path);
            ((TextView) tb.getChildAt(1)).setSingleLine(true);
            ((TextView) tb.getChildAt(1)).setEllipsize(TextUtils.TruncateAt.START);
            r.addView(tb, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            Switch s = makeSwitch();
            s.setChecked(!hidden.contains(path)); // on = shown
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sl.leftMargin = Ui.dpi(12);
            r.addView(s, sl);
            r.setOnClickListener(v -> {
                boolean show = !s.isChecked();
                s.setChecked(show);
                Set<String> set = new HashSet<>(prefs.getStringSet(Prefs.EXCLUDED_FOLDERS, new HashSet<>()));
                if (show) set.remove(path); else set.add(path);
                prefs.edit().putStringSet(Prefs.EXCLUDED_FOLDERS, set).apply();
                libraryDirty = true;
                updateCount.run();
            });
            list.addView(r);
        }
    }

    /** One quiet line at the bottom: icon, name, version and song count. */
    private void aboutRow(LinearLayout parent) {
        LinearLayout r = row();
        r.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(getContext().getApplicationInfo().icon);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dpi(28), Ui.dpi(28));
        il.rightMargin = Ui.dpi(10);
        r.addView(icon, il);
        String version = "1.0";
        try {
            PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            if (pi.versionName != null) version = pi.versionName;
        } catch (Exception ignored) { }
        int songs = Library.get().songs().size();
        TextView t = new TextView(getContext());
        t.setText("Player " + version + "  ·  " + songs + (songs == 1 ? " song" : " songs"));
        t.setTextColor(Ui.TEXT_META);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        r.addView(t);
        parent.addView(r, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void testModeRow(LinearLayout card) {
        Player p = Player.get();
        LinearLayout r = row();
        r.setBackground(Ui.ripple(0, 0));
        r.addView(textBlock("Silent test mode", "No sound, for testing"),
                new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        Switch s = makeSwitch();
        s.setChecked(p.isDebugMute());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sl.leftMargin = Ui.dpi(12);
        r.addView(s, sl);
        r.setOnClickListener(v -> {
            boolean on = !s.isChecked();
            s.setChecked(on);
            p.setDebugMute(on);
            hint.show(on ? "Sound off" : "Sound on", -1);
        });
        card.addView(r);
    }

    private void rescan() {
        if (!Library.hasPermission(getContext())) { hint.show("Allow access to music first", Icons.WARNING); return; }
        hint.show("Scanning…", Icons.REFRESH);
        libraryDirty = false;
        Library.get().reload(getContext().getApplicationContext(), () -> {
            int n = Library.get().songs().size();
            hint.show(n + (n == 1 ? " song found" : " songs found"), Icons.CHECK);
        });
    }
}
