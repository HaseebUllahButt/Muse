package dev.player.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * A dark bottom sheet for menus and small dialogs: optional header (art, title, line), rows with icons, and any
 * custom view. Slides up in 350 ms and down in 200 ms (spec 3.5 popups). Rounded 24 dp top corners.
 */
public final class LibSheet extends Dialog {
    private static final int SHEET_BG = 0xFF1C1C1C;
    public static final int DANGER = 0xFFFF6B6B;

    private final FrameLayout root;
    private final LinearLayout box;
    private final LinearLayout content;
    private final ScrollView scroll;
    private boolean closing;
    private ImageView headerArt;

    public LibSheet(Context c) {
        super(c, android.R.style.Theme_Material_NoActionBar);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        root = new FrameLayout(c);
        root.setOnClickListener(v -> dismiss());

        box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        float r = Ui.dp(24);
        bg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        bg.setColor(SHEET_BG);
        box.setBackground(bg);
        box.setElevation(Ui.dp(10));

        View grip = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(2));
        g.setColor(0xFF444444);
        grip.setBackground(g);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dpi(36), Ui.dpi(4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.topMargin = Ui.dpi(10);
        glp.bottomMargin = Ui.dpi(6);
        box.addView(grip, glp);

        scroll = new ScrollView(c);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, Ui.dpi(8));
        scroll.addView(content);
        box.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(box, blp);
        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            dev.player.Compat.edgeToEdge(w);
            w.setStatusBarColor(0);
            w.setNavigationBarColor(0);
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
                w.setStatusBarContrastEnforced(false);
            }
            dev.player.Compat.lightBarIcons(w);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.6f);
            w.setWindowAnimations(0);
            // Android 10 reports the keyboard only when the window may resize.
            w.setSoftInputMode(dev.player.Compat.R ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                    : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int nav = dev.player.Compat.insets(in, dev.player.Compat.NAV).bottom;
            int ime = dev.player.Compat.ime(in);
            int top = dev.player.Compat.insets(in, dev.player.Compat.STATUS).top;
            box.setPadding(0, 0, 0, Math.max(nav, ime));
            int maxH = v.getHeight() > 0 ? (int) ((v.getHeight() - top) * 0.85f) : 0;
            if (maxH > 0) limitHeight(maxH);
            return dev.player.Compat.consumed(in);
        });
        setOnShowListener(d -> enter());
    }

    private void limitHeight(int maxH) {
        scroll.post(() -> {
            int want = content.getHeight();
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) scroll.getLayoutParams();
            int h = want > maxH ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT;
            if (lp.height != h) { lp.height = h; scroll.setLayoutParams(lp); }
        });
    }

    private void enter() {
        box.setTranslationY(Ui.dp(400));
        box.post(() -> {
            box.setTranslationY(box.getHeight());
            box.animate().translationY(0).setDuration(350).setInterpolator(Ease.DECEL2).start();
        });
    }

    @Override public void dismiss() {
        if (closing || !isShowing()) return;
        closing = true;
        View f = getCurrentFocus();
        if (f != null) {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
        }
        box.animate().translationY(Math.max(box.getHeight(), Ui.dp(200))).setDuration(200)
                .setInterpolator(Ease.ACCEL_DECEL).withEndAction(() -> {
                    try { super.dismiss(); } catch (RuntimeException ignored) { }
                }).start();
    }

    // ---------------- building ----------------

    /** Header with art (shape: LibraryListView.Row.TRACK / CIRCLE, or -1 for an icon only), a title and a line. */
    public LibSheet header(int iconType, CharSequence title, CharSequence sub) {
        Context c = getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dpi(20), Ui.dpi(8), Ui.dpi(20), Ui.dpi(12));
        headerArt = new ImageView(c);
        headerArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ph = new GradientDrawable();
        ph.setCornerRadius(Ui.dp(12));
        ph.setColor(Ui.NO_ART_BG);
        headerArt.setBackground(ph);
        headerArt.setImageDrawable(LibIcons.make(c, iconType, Ui.TEXT_DISABLED, 24));
        headerArt.setScaleType(ImageView.ScaleType.CENTER);
        headerArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(12)); }
        });
        headerArt.setClipToOutline(true);
        row.addView(headerArt, new LinearLayout.LayoutParams(Ui.dpi(52), Ui.dpi(52)));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dpi(14), 0, 0, 0);
        texts.addView(text(c, title, 16, Ui.TEXT_PRIMARY, true, 1));
        if (sub != null && sub.length() > 0) texts.addView(text(c, sub, 13, Ui.TEXT_SECONDARY, false, 1));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(row);
        divider();
        return this;
    }

    /** Sets the header art once it has loaded. */
    public void setHeaderArt(Bitmap b) {
        if (headerArt == null || b == null) return;
        headerArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        headerArt.setImageBitmap(b);
    }

    /** A plain title line (for dialogs). */
    public LibSheet title(CharSequence t) {
        TextView v = text(getContext(), t, 18, Ui.TEXT_PRIMARY, true, 2);
        v.setPadding(Ui.dpi(24), Ui.dpi(10), Ui.dpi(24), Ui.dpi(6));
        content.addView(v);
        return this;
    }

    /** A paragraph of help text. */
    public LibSheet message(CharSequence t) {
        TextView v = text(getContext(), t, 14, Ui.TEXT_SECONDARY, false, 0);
        v.setLineSpacing(Ui.dp(2), 1f);
        v.setPadding(Ui.dpi(24), Ui.dpi(2), Ui.dpi(24), Ui.dpi(10));
        content.addView(v);
        return this;
    }

    /** A menu row; the sheet closes, then the action runs. */
    public LibSheet item(int iconType, CharSequence label, Runnable action) {
        return item(iconType, label, Ui.TEXT_PRIMARY, action);
    }

    /** A menu row in a given text colour (DANGER for delete). */
    public LibSheet item(int iconType, CharSequence label, int color, Runnable action) {
        View v = row(iconType, label, color, null);
        v.setOnClickListener(x -> { dismiss(); if (action != null) action.run(); });
        content.addView(v);
        return this;
    }

    /** A row with a value on the right that stays open when tapped (settings, toggles). Returns the value view. */
    public TextView valueItem(int iconType, CharSequence label, CharSequence value, Consumer<TextView> onTap) {
        TextView[] val = new TextView[1];
        View v = row(iconType, label, Ui.TEXT_PRIMARY, val);
        val[0].setText(value);
        v.setOnClickListener(x -> onTap.accept(val[0]));
        content.addView(v);
        return val[0];
    }

    /** A row with a tick when selected (for choices such as sort order). */
    public LibSheet choice(CharSequence label, boolean selected, CharSequence hint, Runnable action) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dpi(24), 0, Ui.dpi(20), 0);
        r.setBackground(ripple());
        TextView t = text(c, label, 15, selected ? Ui.TEXT_PRIMARY : Ui.TEXT_SECONDARY, selected, 1);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (hint != null) {
            TextView h = text(c, hint, 13, Ui.TEXT_META, false, 1);
            h.setPadding(0, 0, Ui.dpi(12), 0);
            r.addView(h);
        }
        ImageView tick = new ImageView(c);
        tick.setImageDrawable(LibIcons.make(c, LibIcons.CHECK, Ui.TEXT_PRIMARY, 20));
        tick.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        r.addView(tick, new LinearLayout.LayoutParams(Ui.dpi(24), Ui.dpi(24)));
        r.setOnClickListener(x -> { dismiss(); action.run(); });
        content.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(52)));
        return this;
    }

    /** A thin line between groups. */
    public LibSheet divider() {
        View d = new View(getContext());
        d.setBackgroundColor(Ui.SEPARATOR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dpi(0.5f)));
        lp.topMargin = lp.bottomMargin = Ui.dpi(4);
        content.addView(d, lp);
        return this;
    }

    /** Any view. */
    public LibSheet custom(View v) {
        content.addView(v);
        return this;
    }

    /** Two buttons at the bottom right: a plain one and the main one. */
    public LibSheet buttons(CharSequence cancel, CharSequence ok, int okColor, Runnable onOk) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dpi(16), Ui.dpi(8), Ui.dpi(16), Ui.dpi(4));
        if (cancel != null) {
            TextView b = LibEmptyView.pill(c, cancel.toString(), false);
            b.setOnClickListener(v -> dismiss());
            r.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(44)));
        }
        TextView b = LibEmptyView.pill(c, ok.toString(), true);
        if (okColor != 0) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(Ui.dp(24));
            bg.setColor(okColor);
            GradientDrawable mask = new GradientDrawable();
            mask.setCornerRadius(Ui.dp(24));
            mask.setColor(0xFFFFFFFF);
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), bg, mask));
        }
        b.setOnClickListener(v -> { if (onOk != null) onOk.run(); dismiss(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(44));
        lp.leftMargin = Ui.dpi(10);
        r.addView(b, lp);
        content.addView(r);
        return this;
    }

    // ---------------- ready-made dialogs ----------------

    /** Asks yes/no; ok runs only on yes. */
    public static void confirm(Context c, CharSequence title, CharSequence msg, CharSequence okLabel, boolean danger, Runnable ok) {
        new LibSheet(c).title(title).message(msg).buttons("Cancel", okLabel, danger ? DANGER : 0, ok).show();
    }

    /** Asks for a line of text (a name); done gets the trimmed text when it is not empty. */
    public static void input(Context c, CharSequence title, String initial, CharSequence okLabel, Consumer<String> done) {
        LibSheet s = new LibSheet(c);
        s.title(title);
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setText(initial == null ? "" : initial);
        e.setSelectAllOnFocus(true);
        e.setTextColor(Ui.TEXT_PRIMARY);
        e.setHintTextColor(Ui.TEXT_DISABLED);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setPadding(Ui.dpi(18), 0, Ui.dpi(18), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(24));
        bg.setColor(Ui.SURFACE_LIGHT);
        e.setBackground(bg);
        LinearLayout wrap = new LinearLayout(c);
        wrap.setPadding(Ui.dpi(20), Ui.dpi(6), Ui.dpi(20), Ui.dpi(6));
        wrap.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(48)));
        s.custom(wrap);
        Runnable ok = () -> {
            String t = e.getText().toString().trim();
            if (!t.isEmpty()) done.accept(t);
        };
        s.buttons("Cancel", okLabel, 0, ok);
        e.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_DONE || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                ok.run();
                s.dismiss();
                return true;
            }
            return false;
        });
        if (s.getWindow() != null) s.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        s.show();
        e.requestFocus();
        e.postDelayed(() -> {
            InputMethodManager imm = c.getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT);
        }, 150);
    }

    // ---------------- small helpers ----------------

    private View row(int iconType, CharSequence label, int color, TextView[] valueOut) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dpi(24), 0, Ui.dpi(20), 0);
        r.setBackground(ripple());
        if (iconType >= 0) {
            ImageView i = new ImageView(c);
            i.setImageDrawable(LibIcons.make(c, iconType, color == Ui.TEXT_PRIMARY ? Ui.TEXT_SECONDARY : color, 22));
            r.addView(i, new LinearLayout.LayoutParams(Ui.dpi(24), Ui.dpi(24)));
        }
        TextView t = text(c, label, 15, color, false, 1);
        t.setPadding(iconType >= 0 ? Ui.dpi(20) : 0, 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (valueOut != null) {
            TextView v = text(c, "", 14, Ui.TEXT_SECONDARY, false, 1);
            r.addView(v);
            valueOut[0] = v;
        }
        r.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(52)));
        return r;
    }

    private static RippleDrawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, new ColorDrawable(0xFFFFFFFF));
    }

    static TextView text(Context c, CharSequence s, float sp, int color, boolean bold, int lines) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        if (lines > 0) {
            t.setMaxLines(lines);
            t.setEllipsize(TextUtils.TruncateAt.END);
        }
        return t;
    }
}
