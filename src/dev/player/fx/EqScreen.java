package dev.player.fx;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Insets;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen equalizer, kept quiet: a header (close, title, device, on/off), a strip of presets,
 * a "Headphones" line (AutoEq correction under the bands), the 10 band graph, one card with preamp,
 * bass and treble, a small Balance card (balance, width, mono) and a footer with the limiter and reset.
 * Each output device has its own profile; tap the device line to edit or copy another device's.
 * Every change is heard at once (for the device in use) and saved.
 */
public class EqScreen extends FrameLayout implements Eq.Listener {
    private static final long PRESET_ANIM_MS = 380;

    private final Eq eq;
    private final Runnable onClose;
    private final LinearLayout root;
    private final ImageView deviceIcon;
    private final TextView deviceName, deviceHint, errorText;
    private final FxSwitch power, limiter, mono;
    private final TextView hpValue, widthHint;
    private final FxSlider balance, width;
    private HeadphonePicker picker;
    private int padTop, padBottom;
    private final LinearLayout presetRow;
    private final HorizontalScrollView presetScroll;
    private final EqGraphView graph;
    private final FxSlider preamp;
    private final KnobView bass, treble;
    private final ArrayList<TextView> chips = new ArrayList<>();
    private final ArrayList<EqPreset> chipPresets = new ArrayList<>();
    private String chipsKey = "", selectedName, iconKey;
    private ValueAnimator anim;
    private String animLabel;
    private boolean insetsSeen;

    public EqScreen(Context c, Runnable onClose) {
        super(c);
        Ui.init(c);
        this.eq = Eq.get(c);
        this.onClose = onClose;
        setBackgroundColor(FxStyle.BG);
        setClickable(true);                    // nothing falls through to the screen below

        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipToPadding(false);
        addView(root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // ---- header: close, title + device, on/off ----
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dpi(6), 0, Ui.dpi(14), 0);
        ImageView close = new ImageView(c);
        close.setImageDrawable(Icons.make(c, Icons.BACK, Ui.TEXT_PRIMARY, 24));
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setBackground(FxStyle.pressable(null, 24));
        close.setContentDescription("Close");
        close.setOnClickListener(v -> close());
        header.addView(close, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));

        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dpi(4), 0, Ui.dpi(8), 0);
        TextView title = FxStyle.text(c, 22, Ui.TEXT_PRIMARY, true);
        title.setText("Equalizer");
        titles.addView(title);
        LinearLayout device = new LinearLayout(c);
        device.setGravity(Gravity.CENTER_VERTICAL);
        device.setPadding(Ui.dpi(6), Ui.dpi(4), Ui.dpi(10), Ui.dpi(4));
        device.setBackground(FxStyle.pressable(null, 14));
        device.setOnClickListener(v -> showDevices());
        device.setContentDescription("Device profiles");
        deviceIcon = new ImageView(c);
        device.addView(deviceIcon, new LinearLayout.LayoutParams(Ui.dpi(16), Ui.dpi(16)));
        deviceName = FxStyle.text(c, 13, Ui.TEXT_SECONDARY, false);
        deviceName.setSingleLine(true);
        deviceName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        deviceName.setPadding(Ui.dpi(6), 0, Ui.dpi(4), 0);
        deviceName.setMaxWidth(c.getResources().getDisplayMetrics().widthPixels - Ui.dpi(150));
        device.addView(deviceName);
        TextView chevron = FxStyle.text(c, 11, Ui.TEXT_META, false);
        chevron.setText("▾");
        device.addView(chevron);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = -Ui.dpi(6);
        dlp.topMargin = Ui.dpi(2);
        titles.addView(device, dlp);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        power = new FxSwitch(c);
        power.setContentDescription("Equalizer on or off");
        power.setListener((s, on) -> eq.setEnabled(on));
        header.addView(power);
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(72)));

        // one quiet line for "editing another device" or "not available"
        deviceHint = FxStyle.text(c, 13, FxStyle.ACCENT, false);
        deviceHint.setPadding(Ui.dpi(20), 0, Ui.dpi(20), Ui.dpi(8));
        deviceHint.setOnClickListener(v -> eq.editProfile(eq.activeProfile()));
        deviceHint.setVisibility(GONE);
        root.addView(deviceHint);
        errorText = FxStyle.text(c, 13, FxStyle.DANGER, false);
        errorText.setPadding(Ui.dpi(20), 0, Ui.dpi(20), Ui.dpi(8));
        errorText.setVisibility(GONE);
        root.addView(errorText);

        // ---- presets ----
        presetScroll = new HorizontalScrollView(c);
        presetScroll.setHorizontalScrollBarEnabled(false);
        presetScroll.setHorizontalFadingEdgeEnabled(true);
        presetScroll.setFadingEdgeLength(Ui.dpi(20));
        presetScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        presetRow = new LinearLayout(c);
        presetRow.setGravity(Gravity.CENTER_VERTICAL);
        presetRow.setPadding(Ui.dpi(16), 0, Ui.dpi(8), 0);
        presetScroll.addView(presetRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        root.addView(presetScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(46)));

        // ---- headphones: one quiet line that opens the AutoEq search ----
        LinearLayout hp = new LinearLayout(c);
        hp.setGravity(Gravity.CENTER_VERTICAL);
        hp.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
        hp.setBackground(FxStyle.pressable(null, 16));
        hp.setContentDescription("Headphones");
        hp.setOnClickListener(v -> openPicker());
        ImageView hpIcon = new ImageView(c);
        hpIcon.setImageDrawable(new DeviceIcon(AudioOutputs.KIND_WIRED, Ui.TEXT_SECONDARY, 16));
        hp.addView(hpIcon, new LinearLayout.LayoutParams(Ui.dpi(16), Ui.dpi(16)));
        TextView hpLabel = FxStyle.text(c, 14, Ui.TEXT_SECONDARY, false);
        hpLabel.setText("Headphones");
        hpLabel.setPadding(Ui.dpi(10), 0, Ui.dpi(12), 0);
        hp.addView(hpLabel);
        hpValue = FxStyle.text(c, 14, Ui.TEXT_META, false);
        hpValue.setSingleLine(true);
        hpValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hpValue.setGravity(Gravity.END);
        hp.addView(hpValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hpChevron = FxStyle.text(c, 16, Ui.TEXT_META, false);
        hpChevron.setText("  ›");
        hp.addView(hpChevron);
        root.addView(hp, margins(8, 6, 8, 0, Ui.dpi(36)));

        // ---- graph ----
        graph = new EqGraphView(c);
        graph.setBackground(FxStyle.round(FxStyle.CARD, 24));
        graph.setListener(new EqGraphView.Listener() {
            @Override public void onBand(int band, float db) { cancelAnim(); enableOnEdit(); eq.setBand(band, db); }
            @Override public void onBandReset(int band) { animateBand(band); }
            @Override public void onDragState(boolean dragging) { }
        });
        LinearLayout.LayoutParams glp = margins(12, 10, 12, 0, 0);
        glp.weight = 1;
        root.addView(graph, glp);

        // ---- tone card: preamp, bass, treble ----
        LinearLayout tone = new LinearLayout(c);
        tone.setOrientation(LinearLayout.VERTICAL);
        tone.setBackground(FxStyle.round(FxStyle.CARD, 24));
        tone.setPadding(0, Ui.dpi(6), 0, Ui.dpi(6));
        preamp = new FxSlider(c, "Preamp");
        preamp.setListener(new FxSlider.Listener() {
            @Override public void onSlider(float db) { cancelAnim(); enableOnEdit(); eq.setPreamp(db); }
            @Override public void onSliderReset() { animateTone(0); }
        });
        tone.addView(preamp, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(60)));
        LinearLayout knobs = new LinearLayout(c);
        KnobView.Listener kl = new KnobView.Listener() {
            @Override public void onKnob(KnobView k, float db) {
                cancelAnim();
                enableOnEdit();
                if (k == bass) eq.setBass(db); else eq.setTreble(db);
            }
            @Override public void onKnobReset(KnobView k) { animateTone(k == bass ? 1 : 2); }
        };
        bass = new KnobView(c, "Bass");
        bass.setListener(kl);
        bass.setContentDescription("Bass");
        treble = new KnobView(c, "Treble");
        treble.setListener(kl);
        treble.setContentDescription("Treble");
        knobs.addView(bass, new LinearLayout.LayoutParams(0, Ui.dpi(128), 1f));
        knobs.addView(treble, new LinearLayout.LayoutParams(0, Ui.dpi(128), 1f));
        tone.addView(knobs);
        root.addView(tone, margins(12, 10, 12, 0, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- balance card: title + mono, then balance and width side by side ----
        LinearLayout bal = new LinearLayout(c);
        bal.setOrientation(LinearLayout.VERTICAL);
        bal.setBackground(FxStyle.round(FxStyle.CARD, 24));
        bal.setPadding(0, Ui.dpi(4), 0, Ui.dpi(2));
        LinearLayout balHead = new LinearLayout(c);
        balHead.setGravity(Gravity.CENTER_VERTICAL);
        balHead.setPadding(Ui.dpi(18), 0, Ui.dpi(8), 0);
        TextView balTitle = FxStyle.text(c, 14, Ui.TEXT_PRIMARY, true);
        balTitle.setText("Balance");
        balHead.addView(balTitle);
        widthHint = FxStyle.text(c, 12, Ui.TEXT_META, false);
        widthHint.setText("Width is heard on headphones");
        widthHint.setSingleLine(true);
        widthHint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        widthHint.setPadding(Ui.dpi(10), 0, Ui.dpi(8), 0);
        widthHint.setVisibility(INVISIBLE);
        balHead.addView(widthHint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView monoText = FxStyle.text(c, 14, Ui.TEXT_SECONDARY, false);
        monoText.setText("Mono");
        balHead.addView(monoText);
        mono = new FxSwitch(c);
        mono.setContentDescription("Mono (phone setting)");
        mono.setListener((sw, on) -> openMonoSetting());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.leftMargin = Ui.dpi(6);
        balHead.addView(mono, mlp);
        monoText.setOnClickListener(v -> mono.performClick());
        bal.addView(balHead, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(40)));
        LinearLayout balRow = new LinearLayout(c);
        balance = new FxSlider(c, "L·R", -100f, 100f, 0f, 4f, 1f, v -> {
            int p = Math.round(Math.abs(v));
            return p == 0 ? "Centre" : (v < 0 ? "L " : "R ") + p;
        });
        balance.setContentDescription("Balance");
        balance.setListener(new FxSlider.Listener() {
            @Override public void onSlider(float v) { eq.setBalance(v / 100f); }
            @Override public void onSliderReset() { eq.setBalance(0); }
        });
        width = new FxSlider(c, "Width", 100f, 200f, 100f, 4f, 5f, v -> Math.round(v) + "%");
        width.setContentDescription("Stereo width");
        width.setListener(new FxSlider.Listener() {
            @Override public void onSlider(float v) { eq.setWidth(Math.round(v)); }
            @Override public void onSliderReset() { eq.setWidth(100); }
        });
        balRow.addView(balance, new LinearLayout.LayoutParams(0, Ui.dpi(56), 1f));
        balRow.addView(width, new LinearLayout.LayoutParams(0, Ui.dpi(56), 1f));
        bal.addView(balRow);
        root.addView(bal, margins(12, 10, 12, 0, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- footer: limiter and reset ----
        LinearLayout footer = new LinearLayout(c);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
        LinearLayout lim = new LinearLayout(c);
        lim.setGravity(Gravity.CENTER_VERTICAL);
        lim.setPadding(Ui.dpi(8), 0, Ui.dpi(4), 0);
        lim.setBackground(FxStyle.pressable(null, 20));
        TextView limText = FxStyle.text(c, 14, Ui.TEXT_SECONDARY, false);
        limText.setText("Limiter");
        lim.addView(limText);
        limiter = new FxSwitch(c);
        limiter.setContentDescription("Limiter");
        limiter.setListener((s, on) -> eq.setLimiter(on));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.leftMargin = Ui.dpi(8);
        lim.addView(limiter, llp);
        lim.setOnClickListener(v -> limiter.performClick());
        footer.addView(lim, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(44)));
        footer.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView reset = FxDialog.button(c, "Reset", Ui.TEXT_SECONDARY);
        reset.setOnClickListener(v -> resetAll());
        footer.addView(reset);
        root.addView(footer, margins(0, 6, 0, 0, Ui.dpi(48)));

        setOnApplyWindowInsetsListener((v, in) -> {
            insetsSeen = true;
            applyInsets(in);
            return in;
        });
        applyPadding(Ui.dpi(24), Ui.dpi(24));
        sync();
    }

    private LinearLayout.LayoutParams margins(int l, int t, int r, int b, int height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        lp.setMargins(Ui.dpi(l), Ui.dpi(t), Ui.dpi(r), Ui.dpi(b));
        return lp;
    }

    private void applyInsets(WindowInsets in) {
        if (in == null) return;
        Insets bars = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        applyPadding(bars.top, bars.bottom);
    }

    private void applyPadding(int top, int bottom) {
        padTop = top;
        padBottom = bottom;
        root.setPadding(0, top, 0, bottom + Ui.dpi(4));
        if (picker != null) picker.setInsets(top, bottom);
    }

    /** Closes the screen; call from the activity's back handling. Always returns true. */
    public boolean onBack() {
        if (picker != null) return picker.onBack();
        close();
        return true;
    }

    // ---- headphones ----

    private void openPicker() {
        if (picker != null) return;
        cancelAnim();
        picker = new HeadphonePicker(getContext(), this::closePicker);
        picker.setInsets(padTop, padBottom);
        picker.setAlpha(0f);
        picker.setTranslationY(Ui.dp(24));
        addView(picker, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        picker.animate().alpha(1f).translationY(0).setDuration(200).setInterpolator(Ease.OUT_CUBIC).start();
    }

    private void closePicker() {
        HeadphonePicker p = picker;
        if (p == null) return;
        picker = null;
        p.animate().alpha(0f).translationY(Ui.dp(24)).setDuration(160).withEndAction(() -> removeView(p)).start();
    }

    // ---- mono (the phone's own setting) ----

    /**
     * Android's effects work on each channel alone, so the app cannot mix left and right into mono.
     * The phone has a real Mono audio switch in its accessibility settings; this opens it.
     */
    private void openMonoSetting() {
        mono.setChecked(systemMono(), true);
        toast("Mono is a phone setting. Turn on “Mono audio” here.");
        try {
            getContext().startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (RuntimeException e) {
            toast("Can't open the phone's settings");
        }
    }

    private boolean systemMono() {
        try {
            return android.provider.Settings.System.getInt(getContext().getContentResolver(), "master_mono", 0) == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) mono.setChecked(systemMono(), true);
    }

    private void close() {
        cancelAnim();
        if (!eq.isEditingActive()) eq.editProfile(eq.activeProfile());   // next time, open on the device in use
        if (onClose != null) onClose.run();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        eq.addListener(this);
        mono.setChecked(systemMono(), false);
        if (!insetsSeen) applyInsets(getRootWindowInsets());
        requestApplyInsets();
        sync(false);                                // snap: nothing animates while the panel slides in
        snapping = true;
        post(() -> snapping = false);
    }

    @Override protected void onDetachedFromWindow() {
        eq.removeListener(this);
        cancelAnim();
        super.onDetachedFromWindow();
    }

    @Override public void onEqChanged() { sync(); }

    // ---- state to views ----

    private void sync() { sync(isAttachedToWindow() && !snapping); }

    private boolean snapping, chipsSmooth;

    /** State to views; animate = let the switches slide (off while the screen opens). */
    private void sync(boolean animate) {
        chipsSmooth = animate;
        boolean on = eq.isEnabled();
        power.setChecked(on, animate);
        limiter.setChecked(eq.isLimiter(), animate);
        graph.setOn(on);
        preamp.setOn(on);
        bass.setOn(on);
        treble.setOn(on);
        graph.setValues(eq.bands(), eq.bass(), eq.treble());
        String hpName = eq.headphone();
        hpValue.setText(hpName.isEmpty() ? "None" : hpName);
        hpValue.setTextColor(hpName.isEmpty() ? Ui.TEXT_META : on ? FxStyle.ACCENT : FxStyle.ACCENT_DIM);
        balance.setValue(Math.round(eq.balance() * 100f));
        width.setValue(eq.width());
        width.setOn(eq.widthAvailable());
        boolean speakerNow = !AudioOutputs.isHeadset(eq.isEditingActive() ? AudioOutputs.get(getContext()).key() : eq.editingProfile());
        widthHint.setVisibility(eq.width() > 100 && speakerNow ? VISIBLE : INVISIBLE);
        preamp.setValue(eq.preamp());
        bass.setValue(eq.bass());
        treble.setValue(eq.treble());

        String key = eq.editingProfile();
        if (!key.equals(iconKey)) {
            iconKey = key;
            deviceIcon.setImageDrawable(new DeviceIcon(AudioOutputs.kind(key), Ui.TEXT_SECONDARY, 16));
        }
        String label = animLabel != null ? animLabel : eq.presetLabel();
        deviceName.setText(AudioOutputs.label(key) + "  ·  " + (on ? label : "Off"));
        if (eq.isEditingActive()) {
            deviceHint.setVisibility(GONE);
        } else {
            deviceHint.setText("Editing " + AudioOutputs.label(key) + ". Not heard now. Tap to go back to "
                    + AudioOutputs.label(eq.activeProfile()) + ".");
            deviceHint.setVisibility(VISIBLE);
        }
        String err = eq.error();
        errorText.setVisibility(err == null ? GONE : VISIBLE);
        if (err != null) errorText.setText(err + ".");
        syncChips();
    }

    private void syncChips() {
        List<EqPreset> list = eq.presets();
        StringBuilder k = new StringBuilder();
        for (EqPreset p : list) k.append(p.name).append('\n');
        if (!k.toString().equals(chipsKey)) {
            chipsKey = k.toString();
            buildChips(list);
        }
        String sel = animLabel != null ? animLabel : (eq.isModified() ? null : eq.presetName());
        for (int i = 0; i < chips.size(); i++) {
            FxStyle.setChipSelected(chips.get(i), sel != null && chipPresets.get(i).name.equalsIgnoreCase(sel));
        }
        if (sel != null && !sel.equalsIgnoreCase(selectedName == null ? "" : selectedName)) {
            selectedName = sel;
            boolean smooth = chipsSmooth;
            post(() -> scrollToSelected(smooth));
        } else if (sel == null) {
            selectedName = null;
        }
    }

    private void buildChips(List<EqPreset> list) {
        presetRow.removeAllViews();
        chips.clear();
        chipPresets.clear();
        Context c = getContext();
        for (EqPreset p : list) {
            TextView t = FxStyle.chip(c, p.name);
            t.setOnClickListener(v -> choosePreset(p));
            t.setOnLongClickListener(v -> { presetMenu(p); return true; });
            presetRow.addView(t, chipLp());
            chips.add(t);
            chipPresets.add(p);
        }
        TextView save = FxStyle.chip(c, "+");
        save.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20);
        save.setPadding(0, 0, 0, Ui.dpi(2));
        save.setTextColor(Ui.TEXT_SECONDARY);
        save.setBackground(FxStyle.pressable(FxStyle.outline(0xFF3A3A3A, 19), 19));
        save.setContentDescription("Save as a new preset");
        save.setOnClickListener(v -> savePreset());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(38), Ui.dpi(38));
        lp.rightMargin = Ui.dpi(8);
        presetRow.addView(save, lp);
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(38));
        lp.rightMargin = Ui.dpi(8);
        return lp;
    }

    private void scrollToSelected() { scrollToSelected(true); }

    private void scrollToSelected(boolean smooth) {
        if (selectedName == null) return;
        for (int i = 0; i < chips.size(); i++) {
            if (!chipPresets.get(i).name.equalsIgnoreCase(selectedName)) continue;
            TextView t = chips.get(i);
            int target = t.getLeft() - (presetScroll.getWidth() - t.getWidth()) / 2;
            if (smooth) presetScroll.smoothScrollTo(Math.max(0, target), 0);
            else presetScroll.scrollTo(Math.max(0, target), 0);
            return;
        }
    }

    // ---- presets and values ----

    private void enableOnEdit() { if (!eq.isEnabled()) eq.setEnabled(true); }

    private void choosePreset(EqPreset p) {
        enableOnEdit();
        animateTo(p.bands, p.preamp, p.bass, p.treble, p.name, () -> eq.apply(p));
    }

    private void resetAll() {
        EqPreset flat = eq.presets().get(0);
        animateTo(flat.bands, flat.preamp, flat.bass, flat.treble, flat.name, eq::reset);
    }

    private void animateBand(int band) {
        float[] to = eq.bands();
        to[band] = 0;
        animateTo(to, eq.preamp(), eq.bass(), eq.treble(), null, null);
    }

    /** 0 = preamp, 1 = bass, 2 = treble back to 0. */
    private void animateTone(int which) {
        animateTo(eq.bands(), which == 0 ? 0 : eq.preamp(), which == 1 ? 0 : eq.bass(),
                which == 2 ? 0 : eq.treble(), null, null);
    }

    /** Glides all values to the target (and the sound with them), then runs end. */
    private void animateTo(float[] toBands, float toPre, float toBass, float toTreble, String label, Runnable end) {
        cancelAnim();
        float[] fromBands = eq.bands();
        float fromPre = eq.preamp(), fromBass = eq.bass(), fromTreble = eq.treble();
        if (java.util.Arrays.equals(fromBands, toBands) && fromPre == toPre && fromBass == toBass && fromTreble == toTreble) {
            if (end != null) end.run();              // nothing moves: no animation, no redraws
            sync();
            return;
        }
        float[] cur = new float[Eq.BANDS];
        float[] last = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};
        animLabel = label;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(PRESET_ANIM_MS);
        a.setInterpolator(Ease.OUT_CUBIC);
        a.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            float sum = 0;
            for (int i = 0; i < Eq.BANDS; i++) { cur[i] = Ease.lerp(fromBands[i], toBands[i], t); sum += cur[i] * (i + 1); }
            float pre = Ease.lerp(fromPre, toPre, t), bs = Ease.lerp(fromBass, toBass, t), tr = Ease.lerp(fromTreble, toTreble, t);
            // At most once per frame (this listener), and only when a value really moved.
            if (sum == last[0] && pre == last[1] && bs == last[2] && tr == last[3]) return;
            last[0] = sum; last[1] = pre; last[2] = bs; last[3] = tr;
            eq.setAll(cur, pre, bs, tr);
        });
        a.addListener(new AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(Animator x) { cancelled = true; }
            @Override public void onAnimationEnd(Animator x) {
                if (anim == a) anim = null;
                if (cancelled) return;
                animLabel = null;
                eq.setAll(toBands, toPre, toBass, toTreble);
                if (end != null) end.run();
                sync();
            }
        });
        anim = a;
        a.start();
    }

    private void cancelAnim() {
        if (anim != null) { ValueAnimator a = anim; anim = null; a.cancel(); }
        animLabel = null;
    }

    private void savePreset() {
        EqPreset cur = eq.find(eq.presetName());
        String initial = cur != null && !cur.builtIn ? cur.name : "";
        String[] confirmed = {null};
        FxDialog.input(getContext(), "Save preset", initial, "Save", name -> {
            String err = eq.checkName(name);
            if (err != null) return err;
            String n = name.trim();
            if (eq.userExists(n) && !n.equalsIgnoreCase(confirmed[0])) {
                confirmed[0] = n;
                return "“" + n + "” already exists. Tap Save again to replace it.";
            }
            eq.saveAs(n);
            toast("Saved “" + n + "”");
            return null;
        });
    }

    private void presetMenu(EqPreset p) {
        if (p.builtIn) {
            FxDialog.choose(getContext(), p.name, "Built-in preset", new String[] {"Save a copy"}, new Runnable[] {
                    () -> { choosePreset(p); postDelayed(this::savePreset, PRESET_ANIM_MS + 50); }});
            return;
        }
        FxDialog.choose(getContext(), p.name, "Your preset", new String[] {"Rename", "Delete"}, new Runnable[] {
                () -> FxDialog.input(getContext(), "Rename preset", p.name, "Rename", name -> {
                    String err = eq.checkName(name);
                    if (err != null) return err;
                    if (!name.trim().equalsIgnoreCase(p.name) && eq.userExists(name)) return "Another preset has that name";
                    eq.rename(p, name);
                    return null;
                }),
                () -> FxDialog.confirm(getContext(), "Delete “" + p.name + "”?",
                        "The sound stays as it is now. Only the saved preset goes away.", "Delete", true, () -> {
                            eq.delete(p);
                            toast("Deleted “" + p.name + "”");
                        })});
    }

    // ---- device profiles ----

    private void showDevices() {
        Context c = getContext();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(FxDialog.title(c, "Device profiles"));
        TextView sub = FxStyle.text(c, 13, Ui.TEXT_META, false);
        sub.setText(eq.isSingleProfile() ? "One setting is used for every device."
                : "Each device keeps its own setting. It switches by itself when the sound moves.");
        sub.setLineSpacing(Ui.dp(3), 1f);
        sub.setPadding(0, Ui.dpi(8), 0, Ui.dpi(10));
        box.addView(sub);

        Dialog[] d = new Dialog[1];
        List<String> keys = new ArrayList<>();
        if (eq.isSingleProfile()) keys.add(AudioOutputs.ALL); else keys.addAll(eq.knownDevices());
        for (String key : keys) {
            View row = deviceRow(c, key, key.equals(eq.editingProfile()), key.equals(eq.activeProfile()));
            row.setOnClickListener(v -> { d[0].dismiss(); eq.editProfile(key); });
            if (!key.equals(eq.activeProfile()) && !AudioOutputs.SPEAKER.equals(key) && !AudioOutputs.ALL.equals(key)) {
                row.setOnLongClickListener(v -> {
                    d[0].dismiss();
                    FxDialog.confirm(c, "Forget " + AudioOutputs.label(key) + "?",
                            "Its EQ setting is removed. If it connects again, it starts from the current sound.",
                            "Forget", true, () -> eq.forgetProfile(key));
                    return true;
                });
            }
            box.addView(row);
        }

        if (!eq.isSingleProfile() && keys.size() > 1) {
            TextView copy = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, false);
            copy.setText("Copy " + AudioOutputs.label(eq.editingProfile()) + " to…");
            copy.setGravity(Gravity.CENTER_VERTICAL);
            copy.setMinHeight(Ui.dpi(48));
            copy.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
            copy.setBackground(FxStyle.pressable(null, 14));
            copy.setOnClickListener(v -> { d[0].dismiss(); showCopy(); });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = clp.rightMargin = -Ui.dpi(12);
            clp.topMargin = Ui.dpi(4);
            box.addView(copy, clp);
        }

        LinearLayout single = new LinearLayout(c);
        single.setGravity(Gravity.CENTER_VERTICAL);
        single.setPadding(Ui.dpi(12), 0, Ui.dpi(4), 0);
        single.setMinimumHeight(Ui.dpi(52));
        single.setBackground(FxStyle.pressable(null, 14));
        TextView st = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, false);
        st.setText("One profile for all devices");
        single.addView(st, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FxSwitch sw = new FxSwitch(c);
        sw.setChecked(eq.isSingleProfile(), false);
        sw.setListener((s, on) -> { eq.setSingleProfile(on); d[0].dismiss(); });
        single.addView(sw);
        single.setOnClickListener(v -> sw.performClick());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = slp.rightMargin = -Ui.dpi(12);
        box.addView(single, slp);

        TextView done = FxDialog.button(c, "Done", FxStyle.ACCENT);
        box.addView(FxDialog.buttons(c, done));
        d[0] = FxDialog.card(c, box);
        done.setOnClickListener(v -> d[0].dismiss());
        d[0].show();
    }

    private View deviceRow(Context c, String key, boolean editing, boolean active) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dpi(12), Ui.dpi(10), Ui.dpi(12), Ui.dpi(10));
        row.setBackground(FxStyle.pressable(editing ? FxStyle.round(FxStyle.CARD_HI, 14) : null, 14));
        ImageView icon = new ImageView(c);
        icon.setImageDrawable(new DeviceIcon(AudioOutputs.kind(key), editing ? FxStyle.ACCENT : Ui.TEXT_SECONDARY, 22));
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dpi(22), Ui.dpi(22)));
        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(Ui.dpi(14), 0, Ui.dpi(8), 0);
        TextView name = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, editing);
        name.setText(AudioOutputs.label(key));
        name.setSingleLine(true);
        text.addView(name);
        TextView what = FxStyle.text(c, 12, Ui.TEXT_META, false);
        what.setText(eq.profileSummary(key));
        what.setPadding(0, Ui.dpi(4), 0, 0);
        text.addView(what);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (active) {
            TextView now = FxStyle.text(c, 11, FxStyle.ACCENT, true);
            now.setText("IN USE");
            now.setLetterSpacing(0.08f);
            row.addView(now);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = lp.rightMargin = -Ui.dpi(12);
        lp.bottomMargin = Ui.dpi(2);
        row.setLayoutParams(lp);
        return row;
    }

    private void showCopy() {
        String from = eq.editingProfile();
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> acts = new ArrayList<>();
        for (String k : eq.knownDevices()) {
            if (k.equals(from)) continue;
            labels.add(AudioOutputs.label(k));
            acts.add(() -> {
                eq.copyProfile(from, k);
                toast("Copied to " + AudioOutputs.label(k));
            });
        }
        FxDialog.choose(getContext(), "Copy to", "Replaces that device's setting with "
                + AudioOutputs.label(from) + "'s.", labels.toArray(new String[0]), acts.toArray(new Runnable[0]));
    }

    private void toast(String s) { Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show(); }
}
