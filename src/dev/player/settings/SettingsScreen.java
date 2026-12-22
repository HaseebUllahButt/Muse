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
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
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

import dev.player.updates.Updates;
import dev.player.Prefs;
import dev.player.PlayerProfile;
import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.playback.Player;
import dev.player.ui.Ease;
import dev.player.ui.HintToast;
import dev.player.ui.Icons;
import dev.player.ui.PanelFrame;
import dev.player.ui.Palette;
import dev.player.ui.Ui;

/**
 * The settings page: grouped cards (Playback, Audio, Lyrics, Library, Look, About) with switches,
 * sliders and choices for every key in {@link Prefs}. Changes save at once. Library filters
 * (shortest song, hidden folders) trigger one rescan when the page closes.
 */
public class SettingsScreen extends PanelFrame {
    private final SharedPreferences prefs;
    private final HintToast hint;
    private final Runnable rescan;
    private boolean libraryDirty;
    private LinearLayout foldersBlock;
    private Switch installSwitch;
    private View downloadRow, installRow;
    private final SharedPreferences.OnSharedPreferenceChangeListener folderListener = (p, k) -> {
        if (Updates.AUTO.equals(k) || Updates.DOWNLOAD.equals(k)) refreshUpdates();
        if (Updates.INSTALL.equals(k) && installSwitch != null) installSwitch.setChecked(p.getBoolean(k, false));
        if (Prefs.MUSIC_FOLDERS.equals(k) && foldersBlock != null) fillMusicFolders();
    };

    public SettingsScreen(Context c, Runnable onClose, Runnable sound, Runnable sleep, Runnable rescan) {
        super(c, "Settings", onClose);
        this.rescan = rescan;
        prefs = Prefs.get(c);
        LinearLayout b = body();

        section(b, "Profile");
        LinearLayout profile = row();
        profile.setBackground(Ui.ripple(0, 0));
        LinearLayout identity = textBlock(PlayerProfile.name(c), "Your name");
        profile.addView(identity, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView edit = new TextView(c);
        edit.setText("Edit");
        edit.setTextColor(Ui.TEXT_PRIMARY);
        edit.setTextSize(15);
        profile.addView(edit);
        profile.setOnClickListener(v -> PlayerProfile.edit(c,
                () -> ((TextView) identity.getChildAt(0)).setText(PlayerProfile.name(c))));
        card(b).addView(profile);

        section(b, "Color");
        colorChoice(b);

        section(b, "Library");
        LinearLayout card = card(b);
        foldersBlock = new LinearLayout(c);
        foldersBlock.setOrientation(LinearLayout.VERTICAL);
        card.addView(foldersBlock);
        fillMusicFolders();

        section(b, "Playback");
        card = card(b);
        for (String name : new String[]{"Sound", "Sleep timer"}) {
            LinearLayout link = row();
            link.setBackground(Ui.ripple(0, 0));
            link.addView(textBlock(name, null));
            link.setOnClickListener(v -> { if ("Sound".equals(name)) sound.run(); else sleep.run(); });
            card.addView(link);
            sep(card);
        }
        LinearLayout background = row();
        background.setBackground(Ui.ripple(0, 0));
        background.addView(textBlock("Keep listening", "Music and Huddle after you close Muse"));
        background.setOnClickListener(v -> dev.player.BackgroundPlayback.show(c));
        card.addView(background);
        sep(card);
        sliderRow(card, "Crossfade", null,
                Prefs.CROSSFADE_MS, 0, 24, 0, v -> v * 500, ms -> ms / 500,
                v -> v == 0 ? "Off" : String.format(Locale.ROOT, "%.1f s", v / 2f));
        sep(card);
        card.addView(dev.player.fx.ReplayGainSetting.row(c));
        sep(card);
        switchRow(card, "Sleep timer fade", "Fade out over the last 30 seconds", Prefs.SLEEP_FADE, true);
        sep(card);
        switchRow(card, "Lyrics from the internet", "Find timed lyrics online", Prefs.LYRICS_ONLINE, true);
        sep(card);
        switchRow(card, "Covers from the internet", "Find missing covers online over Wi-Fi", Prefs.ART_ONLINE, true);
        sep(card);
        switchRow(card, "Keep screen on", "While the player is open", Prefs.KEEP_SCREEN_ON, false);

        section(b, "Updates");
        card = card(b);
        switchRow(card, "Update alerts", "Check for new versions every six hours", Updates.AUTO, true);
        sep(card);
        downloadRow = switchRow(card, "Download updates", "Use unmetered Wi-Fi or nearby Huddle phones", Updates.DOWNLOAD, true);
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            sep(card);
            installRow = switchRow(card, "Install automatically", "Wait for music and Huddle to stop and the screen to turn off", Updates.INSTALL, false);
        }
        sep(card);
        refreshUpdates();
        LinearLayout check = row();
        check.setBackground(Ui.ripple(0, 0));
        check.addView(textBlock("Check for updates", "Check for a signed Muse update"));
        check.setOnClickListener(v -> Updates.manual((android.app.Activity) c));
        card.addView(check);

        section(b, "Support");
        card = card(b);
        LinearLayout logs = row();
        logs.setBackground(Ui.ripple(0, 0));
        logs.addView(textBlock("Send logs", "Include connected Huddle phones"));
        logs.setOnClickListener(v -> dev.player.huddle.LogReports.send((android.app.Activity) c));
        card.addView(logs);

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

    private void refreshUpdates() {
        boolean alerts = prefs.getBoolean(Updates.AUTO, true);
        downloadRow.setEnabled(alerts);
        downloadRow.setAlpha(alerts ? 1f : 0.45f);
        if (installRow == null) return;
        boolean downloads = alerts && prefs.getBoolean(Updates.DOWNLOAD, true);
        installRow.setEnabled(downloads);
        installRow.setAlpha(downloads ? 1f : 0.45f);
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

    private void colorChoice(LinearLayout parent) {
        RadioGroup group = new RadioGroup(getContext());
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setBackground(Ui.rounded(Ui.NAV_CARD, 28));
        int pad = Ui.dpi(4);
        group.setPadding(pad, pad, pad, pad);
        parent.addView(group, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        for (Palette color : Palette.values()) {
            RadioButton button = new RadioButton(getContext());
            button.setId(View.generateViewId());
            button.setButtonDrawable(null);
            button.setGravity(Gravity.CENTER);
            button.setText(color == Palette.ONYX ? "Onyx" : "Classic");
            button.setTextSize(16);
            button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            button.setMinHeight(Ui.dpi(48));
            button.setTag(color);
            group.addView(button, new RadioGroup.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            if (color == Palette.get(getContext())) group.check(button.getId());
        }
        updateColors(group);
        group.setOnCheckedChangeListener((g, id) -> {
            prefs.edit().putBoolean(Prefs.ONYX, g.findViewById(id).getTag() == Palette.ONYX).apply();
            updateColors(g);
        });
    }

    private void updateColors(RadioGroup group) {
        Palette colors = Palette.get(getContext());
        setBackgroundColor(colors.background);
        for (int i = 0; i < group.getChildCount(); i++) {
            RadioButton button = (RadioButton) group.getChildAt(i);
            button.setBackground(button.isChecked() ? colors.control(true) : Ui.ripple(0, 24));
            button.setTextColor(button.isChecked() ? colors.background : colors.secondary);
        }
    }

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
        if (Updates.INSTALL.equals(key)) installSwitch = s;
        s.setChecked(prefs.getBoolean(key, def));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sl.leftMargin = Ui.dpi(12);
        r.addView(s, sl);
        r.setClickable(true);
        r.setOnClickListener(v -> {
            boolean on = !s.isChecked();
            if (Updates.INSTALL.equals(key) && on) {
                Updates.queue((android.app.Activity) getContext());
                return;
            }
            s.setChecked(on);
            prefs.edit().putBoolean(key, on).apply();
            if (Updates.AUTO.equals(key) || Updates.DOWNLOAD.equals(key) || Updates.INSTALL.equals(key))
                Updates.schedule(getContext());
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
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(48));
        bl.topMargin = Ui.dpi(4);
        col.addView(bar, bl);
        card.addView(col);
        return col;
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
        SeekBar bar = new SeekBar(getContext()) {
            @Override public boolean onTouchEvent(MotionEvent event) {
                // Reserve this gesture before the panel can treat a rightward drag as Back.
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
                boolean handled = super.onTouchEvent(event);
                if (!handled || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                    getParent().requestDisallowInterceptTouchEvent(false);
                return handled;
            }
        };
        bar.setMax(max);
        bar.setProgressTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF555555));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setSplitTrack(false);
        bar.setPadding(Ui.dpi(10), 0, Ui.dpi(10), 0);
        return bar;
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
            String root = dev.player.library.MusicFolders.primaryRoot();
            t.setText(dev.player.library.MusicFolders.inside(path, root) ? "Phone" + path.substring(root.length()) : path);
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
        if (!set.isEmpty()) folderAction(box, "Rescan music folders", Icons.REFRESH, rescan);
        folderAction(box, set.isEmpty() ? "Choose music folder" : "Add folder", Icons.FOLDER, () -> {
            if (getContext() instanceof dev.player.MainActivity) ((dev.player.MainActivity) getContext()).pickMusicFolder();
        });
    }

    private void folderAction(LinearLayout box, String title, int icon, Runnable action) {
        LinearLayout add = row();
        add.setMinimumHeight(Ui.dpi(52));
        add.setPadding(Ui.dpi(20), Ui.dpi(6), Ui.dpi(16), Ui.dpi(10));
        add.setBackground(Ui.ripple(0, 0));
        TextView at = new TextView(getContext());
        at.setText(title);
        at.setTextColor(Ui.TEXT_PRIMARY);
        at.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        at.setTypeface(Typeface.DEFAULT_BOLD);
        at.setCompoundDrawablesRelative(Icons.make(getContext(), icon, Ui.TEXT_PRIMARY, 20), null, null, null);
        at.setCompoundDrawablePadding(Ui.dpi(14));
        add.addView(at);
        add.setOnClickListener(v -> action.run());
        box.addView(add);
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
        t.setText("Muse " + version + "  ·  " + songs + (songs == 1 ? " song" : " songs"));
        t.setTextColor(Ui.TEXT_META);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        r.addView(t);
        parent.addView(r, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }
}
