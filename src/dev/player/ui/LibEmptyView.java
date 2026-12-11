package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Centred message for an empty list: an icon in a soft circle (or a spinner), a title, a line of help and a button. */
public final class LibEmptyView extends LinearLayout {
    private final ImageView icon;
    private final ProgressBar spinner;
    private final TextView title, message, button;

    public LibEmptyView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(Ui.dpi(32), Ui.dpi(48), Ui.dpi(32), Ui.dpi(32));

        icon = new ImageView(c);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Ui.SURFACE);
        icon.setBackground(circle);
        addView(icon, new LayoutParams(Ui.dpi(88), Ui.dpi(88)));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(Ui.TEXT_SECONDARY));
        spinner.setVisibility(GONE);
        addView(spinner, new LayoutParams(Ui.dpi(48), Ui.dpi(48)));

        title = new TextView(c);
        title.setTextColor(Ui.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dpi(20);
        addView(title, tlp);

        message = new TextView(c);
        message.setTextColor(Ui.TEXT_SECONDARY);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        message.setGravity(Gravity.CENTER);
        message.setLineSpacing(Ui.dp(2), 1f);
        LayoutParams mlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dpi(8);
        addView(message, mlp);

        button = pill(c, "", true);
        LayoutParams blp = new LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(48));
        blp.topMargin = Ui.dpi(24);
        addView(button, blp);
    }

    /** A rounded pill button; filled = white with black text, else a dark surface with white text. */
    public static TextView pill(Context c, String text, boolean filled) {
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(filled ? 0xFF000000 : Ui.TEXT_PRIMARY);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dpi(28), 0, Ui.dpi(28), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(24));
        bg.setColor(filled ? Ui.TEXT_PRIMARY : Ui.SURFACE);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(24));
        mask.setColor(0xFFFFFFFF);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(filled ? 0x33000000 : Ui.RIPPLE), bg, mask));
        return b;
    }

    /** Sets the content; iconType -1 shows a spinner; button null hides it. */
    public void set(int iconType, CharSequence t, CharSequence msg, CharSequence buttonText, Runnable action) {
        boolean spin = iconType < 0;
        spinner.setVisibility(spin ? VISIBLE : GONE);
        icon.setVisibility(spin ? GONE : VISIBLE);
        if (!spin) icon.setImageDrawable(LibIcons.make(getContext(), iconType, Ui.TEXT_SECONDARY, 40));
        title.setText(t);
        message.setText(msg);
        message.setVisibility(msg == null || msg.length() == 0 ? GONE : VISIBLE);
        button.setText(buttonText);
        button.setVisibility(buttonText == null ? GONE : VISIBLE);
        button.setOnClickListener(action == null ? null : v -> action.run());
    }
}
