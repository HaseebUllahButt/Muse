package dev.player.fx;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.player.ui.Ui;

import java.util.function.Function;

/** Dark rounded dialogs in the app's style: a card, a title, content and text buttons. */
final class FxDialog {
    private FxDialog() {}

    /** Wraps content in a rounded dark card shown as a dialog (not shown yet). */
    static Dialog card(Context c, View content) {
        Dialog d = new Dialog(c, android.R.style.Theme_Material_Dialog_NoActionBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(FxStyle.round(0xFF1C1C1C, 28));
        card.setPadding(Ui.dpi(24), Ui.dpi(22), Ui.dpi(24), Ui.dpi(14));
        card.setElevation(Ui.dp(10));
        card.setClipChildren(false);          // rows reach into the padding so their press shade lines up
        card.setClipToPadding(false);
        if (content instanceof ViewGroup) ((ViewGroup) content).setClipChildren(false);
        card.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            int screen = c.getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min(screen - Ui.dpi(32), Ui.dpi(420)), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.6f);
        }
        return d;
    }

    static TextView title(Context c, String s) {
        TextView t = FxStyle.text(c, 20, Ui.TEXT_PRIMARY, true);
        t.setText(s);
        return t;
    }

    static TextView button(Context c, String label, int color) {
        TextView b = FxStyle.text(c, 15, color, true);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(Ui.dpi(64));
        b.setPadding(Ui.dpi(16), Ui.dpi(12), Ui.dpi(16), Ui.dpi(12));
        b.setBackground(FxStyle.pressable(null, 20));
        return b;
    }

    /** A row of buttons aligned to the right. */
    static LinearLayout buttons(Context c, View... bs) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(12), 0, 0);
        for (View b : bs) row.addView(b);
        return row;
    }

    /**
     * Asks for a name. onOk returns an error message to show (dialog stays) or null to close.
     */
    static void input(Context c, String titleText, String initial, String okLabel, Function<String, String> onOk) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(title(c, titleText));

        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        e.setTextColor(Ui.TEXT_PRIMARY);
        e.setHintTextColor(Ui.TEXT_DISABLED);
        e.setHint("Preset name");
        e.setBackground(FxStyle.round(0xFF2A2A2A, 14));
        e.setPadding(Ui.dpi(16), Ui.dpi(14), Ui.dpi(16), Ui.dpi(14));
        if (initial != null) { e.setText(initial); e.setSelection(initial.length()); }
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dpi(18);
        box.addView(e, elp);

        TextView err = FxStyle.text(c, 13, FxStyle.DANGER, false);
        err.setPadding(Ui.dpi(4), Ui.dpi(8), 0, 0);
        err.setVisibility(View.GONE);
        box.addView(err);

        TextView cancel = button(c, "Cancel", Ui.TEXT_SECONDARY);
        TextView ok = button(c, okLabel, FxStyle.ACCENT);
        box.addView(buttons(c, cancel, ok));

        Dialog d = card(c, box);
        cancel.setOnClickListener(v -> d.dismiss());
        Runnable submit = () -> {
            String msg = onOk.apply(e.getText().toString());
            if (msg == null) { d.dismiss(); return; }
            err.setText(msg);
            err.setVisibility(View.VISIBLE);
        };
        ok.setOnClickListener(v -> submit.run());
        e.setOnEditorActionListener((v, id, ev) -> { submit.run(); return true; });
        Window w = d.getWindow();
        if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        e.requestFocus();
    }

    /** Asks "are you sure". */
    static void confirm(Context c, String titleText, String message, String okLabel, boolean danger, Runnable onOk) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(title(c, titleText));
        if (message != null) {
            TextView m = FxStyle.text(c, 15, Ui.TEXT_SECONDARY, false);
            m.setText(message);
            m.setLineSpacing(Ui.dp(3), 1f);
            m.setPadding(0, Ui.dpi(12), 0, 0);
            box.addView(m);
        }
        TextView cancel = button(c, "Cancel", Ui.TEXT_SECONDARY);
        TextView ok = button(c, okLabel, danger ? FxStyle.DANGER : FxStyle.ACCENT);
        box.addView(buttons(c, cancel, ok));
        Dialog d = card(c, box);
        cancel.setOnClickListener(v -> d.dismiss());
        ok.setOnClickListener(v -> { d.dismiss(); onOk.run(); });
        d.show();
    }

    /** A list of choices; pick one to run it. */
    static void choose(Context c, String titleText, String message, String[] labels, Runnable[] actions) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(title(c, titleText));
        if (message != null) {
            TextView m = FxStyle.text(c, 14, Ui.TEXT_META, false);
            m.setText(message);
            m.setLineSpacing(Ui.dp(3), 1f);
            m.setPadding(0, Ui.dpi(8), 0, Ui.dpi(4));
            box.addView(m);
        }
        Dialog[] holder = new Dialog[1];
        for (int i = 0; i < labels.length; i++) {
            TextView row = FxStyle.text(c, 16, i == labels.length - 1 && labels[i].startsWith("Delete")
                    ? FxStyle.DANGER : Ui.TEXT_PRIMARY, false);
            row.setText(labels[i]);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(Ui.dpi(50));
            row.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
            row.setBackground(FxStyle.pressable(null, 14));
            Runnable act = actions[i];
            row.setOnClickListener(v -> { holder[0].dismiss(); act.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = lp.rightMargin = -Ui.dpi(12);
            box.addView(row, lp);
        }
        TextView cancel = button(c, "Close", Ui.TEXT_SECONDARY);
        box.addView(buttons(c, cancel));
        holder[0] = card(c, box);
        cancel.setOnClickListener(v -> holder[0].dismiss());
        holder[0].show();
    }
}
