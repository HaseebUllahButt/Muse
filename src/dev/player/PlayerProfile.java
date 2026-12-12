package dev.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import dev.player.ui.Ui;

/** One display name for the player, nearby discovery and shared music. */
public final class PlayerProfile {
    private static final String NAME = "profile_name";
    private static final int LIMIT = 40;
    private PlayerProfile() {}

    private static String clean(String text) {
        if (text == null) return "";
        String n = text.replaceAll("[\\p{Cntrl}]", "")
                .replaceAll("^[\\p{Z}\\p{Cf}]+|[\\p{Z}\\p{Cf}]+$", "");
        if (n.length() <= LIMIT) return n;
        return n.substring(0, Character.isHighSurrogate(n.charAt(LIMIT - 1)) ? LIMIT - 1 : LIMIT).trim();
    }

    public static String name(Context c) {
        SharedPreferences settings = Prefs.get(c);
        if (settings.contains(NAME)) return settings.getString(NAME, "");

        // Older versions could save the phone name as if the listener had entered it.
        SharedPreferences old = c.getSharedPreferences("huddle", Context.MODE_PRIVATE);
        String previous = clean(settings.getString("display_name", old.getString("name", "")));
        if (!previous.isEmpty() && (previous.equals(clean(Build.MODEL))
                || previous.equals(clean(Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME))))) {
            previous = "";
        }
        settings.edit().remove("display_name").putString(NAME, previous).apply();
        old.edit().remove("name").apply();
        return previous;
    }

    public static boolean configured(Context c) { return !name(c).isEmpty(); }

    static boolean save(Context c, String text) {
        String value = clean(text);
        if (value.isEmpty()) return false;
        Prefs.get(c).edit().putString(NAME, value).apply();
        return true;
    }

    static void welcome(Activity activity, Runnable done) {
        Ui.init(activity);
        ScrollView page = (ScrollView) activity.getLayoutInflater().inflate(R.layout.welcome, null);
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        EditText input = page.findViewById(R.id.profile_name);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(LIMIT)});
        input.setBackground(Ui.rounded(Ui.SURFACE, 18));
        Button next = page.findViewById(R.id.continue_button);
        next.setBackground(Ui.ripple(Ui.ACCENT, 28));
        next.setAlpha(0.4f);
        Ui.pressScale(next, 0.97f);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable text) {
                next.setEnabled(!clean(text.toString()).isEmpty());
                next.setAlpha(next.isEnabled() ? 1f : 0.4f);
            }
        });
        next.setOnClickListener(v -> {
            if (!save(activity, input.getText().toString())) return;
            activity.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            done.run();
        });
        input.setOnEditorActionListener((v, action, key) -> {
            if (action != EditorInfo.IME_ACTION_DONE && (key == null || key.getKeyCode() != KeyEvent.KEYCODE_ENTER)) return false;
            if (next.isEnabled() && (key == null || key.getAction() == KeyEvent.ACTION_DOWN)) next.performClick();
            return true;
        });
        activity.setContentView(page);
        input.requestFocus();
        input.post(() -> {
            if (input.hasFocus() && input.isAttachedToWindow()) input.getWindowInsetsController().show(WindowInsets.Type.ime());
        });
    }

    public static void edit(Context c, Runnable done) {
        EditText input = new EditText(c);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PERSON_NAME | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(LIMIT)});
        input.setText(name(c));
        input.setHint("Your name");
        input.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(c);
        int pad = Math.round(20 * c.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Edit your name")
                .setMessage("Friends see this name in Huddle and on songs you share.")
                .setView(box).setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!save(c, input.getText().toString())) { input.setError("Enter your name"); return; }
            dialog.dismiss();
            if (done != null) done.run();
        });
    }
}
