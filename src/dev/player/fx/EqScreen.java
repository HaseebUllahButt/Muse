package dev.player.fx;

import android.animation.ValueAnimator;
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
 * Full-screen equalizer: header with close and on/off, a strip of presets, the 10 band graph,
 * a preamp slider, bass and treble knobs, the limiter, reset, and the automatic preset for the
 * current output (speaker, headphones or a Bluetooth device). All changes are heard at once and saved.
 */
public class EqScreen extends FrameLayout implements Eq.Listener {
    private static final long PRESET_ANIM_MS = 380;

    private final Eq eq;
    private final Runnable onClose;
    private final LinearLayout root;
    private final TextView subtitle, onLabel, errorBanner, outputName, outputAuto;
    private final FxSwitch power, limiter;
    private final LinearLayout presetRow;
    private final HorizontalScrollView presetScroll;
    private final EqGraphView graph;
    private final FxSlider preamp;
    private final KnobView bass, treble;
    private final ArrayList<TextView> chips = new ArrayList<>();
    private final ArrayList<EqPreset> chipPresets = new ArrayList<>();
    private String chipsKey = "", selectedName;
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

        // ---- header ----
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dpi(8), 0, Ui.dpi(12), 0);
        ImageView close = new ImageView(c);
        close.setImageDrawable(Icons.make(c, Icons.BACK, Ui.TEXT_PRIMARY, 24));
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setBackground(FxStyle.pressable(null, 24));
        close.setContentDescription("Close");
        close.setOnClickListener(v -> close());
        header.addView(close, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));

        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dpi(6), 0, 0, 0);
        TextView title = FxStyle.text(c, 22, Ui.TEXT_PRIMARY, true);
        title.setText("Equalizer");
        titles.addView(title);
        subtitle = FxStyle.text(c, 13, FxStyle.ACCENT, false);
        subtitle.setPadding(0, Ui.dpi(5), 0, 0);
        subtitle.setSingleLine(true);
        titles.addView(subtitle);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        onLabel = FxStyle.text(c, 13, Ui.TEXT_SECONDARY, true);
        onLabel.setPadding(0, 0, Ui.dpi(6), 0);
        header.addView(onLabel);
        power = new FxSwitch(c);
        power.setContentDescription("Equalizer on or off");
        power.setListener((s, on) -> eq.setEnabled(on));
        header.addView(power);
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(64)));

        errorBanner = FxStyle.text(c, 14, 0xFFFFD2C8, false);
        errorBanner.setBackground(FxStyle.round(0xFF3A1E1A, 16));
        errorBanner.setPadding(Ui.dpi(16), Ui.dpi(12), Ui.dpi(16), Ui.dpi(12));
        errorBanner.setVisibility(GONE);
        root.addView(errorBanner, margins(16, 0, 16, 8, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- presets ----
        presetScroll = new HorizontalScrollView(c);
        presetScroll.setHorizontalScrollBarEnabled(false);
        presetScroll.setHorizontalFadingEdgeEnabled(true);
        presetScroll.setFadingEdgeLength(Ui.dpi(20));
        presetScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        presetRow = new LinearLayout(c);
        presetRow.setGravity(Gravity.CENTER_VERTICAL);
        presetRow.setPadding(Ui.dpi(16), 0, Ui.dpi(16), 0);
        presetScroll.addView(presetRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        root.addView(presetScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(48)));

        // ---- graph ----
        FrameLayout graphCard = new FrameLayout(c);
        graphCard.setBackground(FxStyle.round(FxStyle.CARD, 24));
        graph = new EqGraphView(c);
        graph.setListener(new EqGraphView.Listener() {
            @Override public void onBand(int band, float db) { cancelAnim(); enableOnEdit(); eq.setBand(band, db); }
            @Override public void onBandReset(int band) { animateBand(band); }
            @Override public void onDragState(boolean dragging) { }
        });
        graphCard.addView(graph, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams glp = margins(12, 8, 12, 0, 0);
        glp.weight = 1;
        root.addView(graphCard, glp);

        // ---- preamp ----
        preamp = new FxSlider(c, "Preamp");
        preamp.setBackground(FxStyle.round(FxStyle.CARD, 24));
        preamp.setListener(new FxSlider.Listener() {
            @Override public void onSlider(float db) { cancelAnim(); enableOnEdit(); eq.setPreamp(db); }
            @Override public void onSliderReset() { animateTone(0); }
        });
        root.addView(preamp, margins(12, 10, 12, 0, Ui.dpi(64)));

        // ---- knobs, limiter and reset ----
        LinearLayout tone = new LinearLayout(c);
        tone.setGravity(Gravity.CENTER_VERTICAL);
        tone.setBackground(FxStyle.round(FxStyle.CARD, 24));
        tone.setPadding(Ui.dpi(4), Ui.dpi(10), Ui.dpi(12), Ui.dpi(8));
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
        tone.addView(bass, new LinearLayout.LayoutParams(0, Ui.dpi(132), 1f));
        tone.addView(treble, new LinearLayout.LayoutParams(0, Ui.dpi(132), 1f));

        LinearLayout side = new LinearLayout(c);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout limRow = new LinearLayout(c);
        limRow.setOrientation(LinearLayout.VERTICAL);
        limRow.setGravity(Gravity.CENTER);
        limRow.setBackground(FxStyle.round(FxStyle.CARD_HI, 18));
        limRow.setPadding(Ui.dpi(8), Ui.dpi(10), Ui.dpi(8), Ui.dpi(8));
        TextView limTitle = FxStyle.text(c, 13, Ui.TEXT_PRIMARY, true);
        limTitle.setText("Limiter");
        limRow.addView(limTitle);
        limiter = new FxSwitch(c);
        limiter.setContentDescription("Limiter");
        limiter.setListener((s, on) -> eq.setLimiter(on));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(6);
        limRow.addView(limiter, slp);
        limRow.setOnClickListener(v -> limiter.performClick());
        side.addView(limRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView reset = FxStyle.text(c, 14, Ui.TEXT_PRIMARY, true);
        reset.setText("Reset");
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(FxStyle.pressable(FxStyle.outline(0xFF444444, 18), 18));
        reset.setOnClickListener(v -> resetAll());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(40));
        rlp.topMargin = Ui.dpi(10);
        side.addView(reset, rlp);
        tone.addView(side, new LinearLayout.LayoutParams(Ui.dpi(104), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(tone, margins(12, 10, 12, 0, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- output ----
        LinearLayout out = new LinearLayout(c);
        out.setGravity(Gravity.CENTER_VERTICAL);
        out.setPadding(Ui.dpi(18), 0, Ui.dpi(18), 0);
        out.setBackground(FxStyle.pressable(FxStyle.round(FxStyle.CARD, 24), 24));
        out.setOnClickListener(v -> showOutputChoices());
        LinearLayout outText = new LinearLayout(c);
        outText.setOrientation(LinearLayout.VERTICAL);
        TextView outCap = FxStyle.text(c, 11, Ui.TEXT_META, false);
        outCap.setText("PLAYING THROUGH");
        outCap.setLetterSpacing(0.08f);
        outText.addView(outCap);
        outputName = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, true);
        outputName.setSingleLine(true);
        outputName.setPadding(0, Ui.dpi(5), 0, 0);
        outText.addView(outputName);
        out.addView(outText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        outputAuto = FxStyle.text(c, 13, Ui.TEXT_SECONDARY, true);
        outputAuto.setSingleLine(true);
        outputAuto.setPadding(Ui.dpi(12), Ui.dpi(7), Ui.dpi(12), Ui.dpi(7));
        out.addView(outputAuto);
        root.addView(out, margins(12, 10, 12, 0, Ui.dpi(60)));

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
        root.setPadding(0, top + Ui.dpi(4), 0, bottom + Ui.dpi(12));
    }

    /** Closes the screen (also what the back button should do). */
    public boolean onBack() { close(); return true; }

    private void close() {
        cancelAnim();
        if (onClose != null) onClose.run();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        eq.addListener(this);
        if (!insetsSeen) applyInsets(getRootWindowInsets());
        requestApplyInsets();
        sync();
        post(this::scrollToSelected);
    }

    @Override protected void onDetachedFromWindow() {
        eq.removeListener(this);
        cancelAnim();
        super.onDetachedFromWindow();
    }

    @Override public void onEqChanged() { sync(); }

    // ---- state to views ----

    private void sync() {
        boolean on = eq.isEnabled();
        power.setChecked(on, true);
        onLabel.setText(on ? "On" : "Off");
        onLabel.setTextColor(on ? Ui.TEXT_PRIMARY : Ui.TEXT_META);
        limiter.setChecked(eq.isLimiter(), true);
        graph.setOn(on);
        preamp.setOn(on);
        bass.setOn(on);
        treble.setOn(on);
        if (!graph.isDragging()) graph.setValues(eq.bands(), eq.bass(), eq.treble());
        else graph.setValues(eq.bands(), eq.bass(), eq.treble());
        preamp.setValue(eq.preamp());
        bass.setValue(eq.bass());
        treble.setValue(eq.treble());

        String label = animLabel != null ? animLabel : eq.presetLabel();
        subtitle.setText(on ? label : label + "  ·  off");
        subtitle.setTextColor(on ? FxStyle.ACCENT : Ui.TEXT_META);

        String err = eq.error();
        errorBanner.setVisibility(err == null ? GONE : VISIBLE);
        if (err != null) errorBanner.setText(err + ". You can still set it up; it may work with another output.");

        String key = eq.output();
        outputName.setText(AudioOutputs.label(key));
        String auto = eq.autoPreset(key);
        outputAuto.setText(auto == null ? "Auto preset: off" : "Auto: " + auto);
        outputAuto.setTextColor(auto == null ? Ui.TEXT_META : 0xFF1A1A1A);
        outputAuto.setBackground(auto == null ? FxStyle.round(FxStyle.CHIP, 16) : FxStyle.round(FxStyle.ACCENT, 16));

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
            EqPreset p = chipPresets.get(i);
            FxStyle.setChipSelected(chips.get(i), sel != null && p.name.equalsIgnoreCase(sel));
        }
        if (sel != null && !sel.equalsIgnoreCase(selectedName == null ? "" : selectedName)) {
            selectedName = sel;
            post(this::scrollToSelected);
        } else if (sel == null) {
            selectedName = null;
        }
    }

    private void buildChips(List<EqPreset> list) {
        presetRow.removeAllViews();
        chips.clear();
        chipPresets.clear();
        Context c = getContext();
        TextView save = FxStyle.chip(c, "+  Save");
        save.setTextColor(FxStyle.ACCENT);
        save.setBackground(FxStyle.pressable(FxStyle.outline((FxStyle.ACCENT & 0x00FFFFFF) | 0x90000000, 19), 19));
        save.setOnClickListener(v -> savePreset());
        presetRow.addView(save, chipLp());
        boolean userStarted = false;
        for (EqPreset p : list) {
            if (!p.builtIn && !userStarted) {
                userStarted = true;
                View sep = new View(c);
                sep.setBackgroundColor(0xFF333333);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(1), Ui.dpi(22));
                lp.rightMargin = Ui.dpi(8);
                presetRow.addView(sep, lp);
            }
            TextView t = FxStyle.chip(c, p.name);
            t.setOnClickListener(v -> choosePreset(p));
            t.setOnLongClickListener(v -> { presetMenu(p); return true; });
            presetRow.addView(t, chipLp());
            chips.add(t);
            chipPresets.add(p);
        }
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(38));
        lp.rightMargin = Ui.dpi(8);
        return lp;
    }

    private void scrollToSelected() {
        if (selectedName == null) return;
        for (int i = 0; i < chips.size(); i++) {
            if (!chipPresets.get(i).name.equalsIgnoreCase(selectedName)) continue;
            TextView t = chips.get(i);
            int target = t.getLeft() - (presetScroll.getWidth() - t.getWidth()) / 2;
            presetScroll.smoothScrollTo(Math.max(0, target), 0);
            return;
        }
    }

    // ---- actions ----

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

    private void animateTo(float[] toBands, float toPre, float toBass, float toTreble, String label, Runnable end) {
        cancelAnim();
        float[] fromBands = eq.bands();
        float fromPre = eq.preamp(), fromBass = eq.bass(), fromTreble = eq.treble();
        float[] cur = new float[Eq.BANDS];
        animLabel = label;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(PRESET_ANIM_MS);
        a.setInterpolator(Ease.OUT_CUBIC);
        a.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            for (int i = 0; i < Eq.BANDS; i++) cur[i] = Ease.lerp(fromBands[i], toBands[i], t);
            eq.setAll(cur, Ease.lerp(fromPre, toPre, t), Ease.lerp(fromBass, toBass, t), Ease.lerp(fromTreble, toTreble, t));
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator x) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator x) {
                if (anim == a) anim = null;
                animLabel = null;
                if (cancelled) return;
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
        String preset = eq.presetName();
        EqPreset cur = eq.find(preset);
        String initial = cur != null && !cur.builtIn ? cur.name : "";
        String[] confirmed = {null};
        FxDialog.input(getContext(), "Save preset", initial, "Save", name -> {
            String err = eq.checkName(name, null);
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
        String key = eq.output();
        String outLabel = AudioOutputs.label(key);
        boolean isAuto = p.name.equalsIgnoreCase(eq.autoPreset(key) == null ? "" : eq.autoPreset(key));
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> acts = new ArrayList<>();
        labels.add(isAuto ? "Stop using it for " + outLabel : "Use it for " + outLabel + " automatically");
        acts.add(() -> {
            eq.setAutoPreset(key, isAuto ? null : p.name);
            toast(isAuto ? "Auto preset off for " + outLabel : "“" + p.name + "” will be used for " + outLabel);
        });
        if (p.builtIn) {
            labels.add("Save a copy");
            acts.add(() -> {
                choosePreset(p);
                postDelayed(this::savePreset, PRESET_ANIM_MS + 50);
            });
        } else {
            labels.add("Rename");
            acts.add(() -> FxDialog.input(getContext(), "Rename preset", p.name, "Rename", name -> {
                String err = eq.checkName(name, p.name);
                if (err != null) return err;
                if (!name.trim().equalsIgnoreCase(p.name) && eq.userExists(name)) return "Another preset has that name";
                eq.rename(p, name);
                return null;
            }));
            labels.add("Delete");
            acts.add(() -> FxDialog.confirm(getContext(), "Delete “" + p.name + "”?",
                    "The sound stays as it is now. Only the saved preset goes away.", "Delete", true, () -> {
                        eq.delete(p);
                        toast("Deleted “" + p.name + "”");
                    }));
        }
        FxDialog.choose(getContext(), p.name, p.builtIn ? "Built-in preset" : "Your preset",
                labels.toArray(new String[0]), acts.toArray(new Runnable[0]));
    }

    private void showOutputChoices() {
        String key = eq.output();
        String outLabel = AudioOutputs.label(key);
        String auto = eq.autoPreset(key);
        String current = eq.isModified() ? null : eq.presetName();
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> acts = new ArrayList<>();
        if (current != null && !current.equalsIgnoreCase(auto == null ? "" : auto)) {
            labels.add("Always use “" + current + "” here");
            acts.add(() -> {
                eq.setAutoPreset(key, current);
                toast("“" + current + "” will be used for " + outLabel);
            });
        }
        if (auto != null) {
            labels.add("Turn off auto preset");
            acts.add(() -> eq.setAutoPreset(key, null));
        }
        String msg;
        if (auto != null) {
            msg = "“" + auto + "” is picked every time sound switches to " + outLabel + ".";
        } else if (current == null) {
            msg = "Pick or save a preset first. Then you can have it picked by itself every time sound switches to "
                    + outLabel + ".";
        } else {
            msg = "Have a preset picked by itself every time sound switches to " + outLabel + ".";
        }
        FxDialog.choose(getContext(), outLabel, msg, labels.toArray(new String[0]), acts.toArray(new Runnable[0]));
    }

    private void toast(String s) { Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show(); }
}
