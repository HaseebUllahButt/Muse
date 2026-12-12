package dev.player;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;

/** One display name for the player, nearby discovery and shared music. */
public final class PlayerProfile {
    private static final String NAME = "display_name";
    private PlayerProfile() {}

    private static String device(Context c) {
        String d = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        return d == null || d.trim().isEmpty() ? Build.MODEL : d;
    }

    private static String clean(String text) {
        String n = text.replaceAll("[\\p{Cntrl}]", "").trim();
        return n.substring(0, Math.min(40, n.length()));
    }

    public static String name(Context c) {
        SharedPreferences settings = Prefs.get(c);
        if (!settings.contains(NAME)) {
            SharedPreferences old = c.getSharedPreferences("huddle", Context.MODE_PRIVATE);
            String previous = clean(old.getString("name", ""));
            if (!previous.isEmpty()) {
                settings.edit().putString(NAME, previous).apply();
                old.edit().remove("name").apply();
            }
        }
        return settings.getString(NAME, clean(device(c)));
    }

    public static boolean configured(Context c) {
        name(c);
        return Prefs.get(c).contains(NAME);
    }

    public static void edit(Context c, Runnable done) {
        boolean first = !configured(c);
        EditText input = new EditText(c);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        input.setText(first ? "" : name(c));
        input.setHint("Your name");
        input.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(c);
        int pad = Math.round(20 * c.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(first ? "What’s your name?" : "Edit your name")
                .setMessage("This is your player profile. Others see your name in Huddle and save your songs under it in Music.")
                .setView(box).setPositiveButton("Save", null)
                .setNegativeButton(first ? "Use device name" : "Cancel", (d, w) -> {
                    if (first) save(c, clean(device(c)), done);
                }).create();
        dialog.setCancelable(!first);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = clean(input.getText().toString());
            if (value.isEmpty()) { input.setError("Enter your name"); return; }
            dialog.dismiss();
            save(c, value, done);
        });
    }

    private static void save(Context c, String name, Runnable done) {
        Prefs.get(c).edit().putString(NAME, name).apply();
        if (done != null) done.run();
    }
}
