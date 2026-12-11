package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Fixed bar over a library list: back button, a small title and action buttons. It is see-through at the top of
 * the list and fades to near-black (with the title) once the big title has scrolled away.
 */
public final class LibTopBar extends FrameLayout {
    /** Bar height below the status bar. */
    public static final float HEIGHT_DP = 56;

    private final ImageView back;
    private final TextView title;
    private final LinearLayout actions;
    private final Paint bg = new Paint(), line = new Paint();
    private int topInset;
    private float scrolled;
    private boolean titleAlways;

    public LibTopBar(Context c) {
        super(c);
        setWillNotDraw(false);
        bg.setColor(0xFF0A0A0A);
        line.setColor(Ui.SEPARATOR);
        back = button(c, Icons.BACK, "Back");
        back.setVisibility(GONE);
        LayoutParams blp = new LayoutParams(Ui.dpi(48), Ui.dpi(48), Gravity.START | Gravity.BOTTOM);
        blp.leftMargin = Ui.dpi(4);
        blp.bottomMargin = Ui.dpi(4);
        addView(back, blp);

        title = new TextView(c);
        title.setTextColor(Ui.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setAlpha(0f);
        addView(title, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dpi(56), Gravity.BOTTOM));

        actions = new LinearLayout(c);
        actions.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LayoutParams alp = new LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dpi(56), Gravity.END | Gravity.BOTTOM);
        alp.rightMargin = Ui.dpi(6);
        addView(actions, alp);
        layoutTitle();
    }

    static ImageView button(Context c, int icon, String desc) {
        ImageView b = new ImageView(c);
        b.setImageDrawable(LibIcons.make(c, icon, Ui.TEXT_PRIMARY, 24));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(desc);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(0xFFFFFFFF);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, mask));
        return b;
    }

    /** Space for the status bar, px. */
    public void setTopInset(int px) {
        if (px == topInset) return;
        topInset = px;
        requestLayout();
    }

    /** Full bar height including the status bar, px. */
    public int barHeight() { return topInset + Ui.dpi(HEIGHT_DP); }

    @Override protected void onMeasure(int w, int h) {
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(barHeight(), MeasureSpec.EXACTLY));
    }

    /** Shows the back button with the given icon (Icons.BACK, LibIcons.CLOSE...); null hides it. */
    public void setBack(int icon, Runnable action) {
        back.setVisibility(action == null ? GONE : VISIBLE);
        back.setImageDrawable(LibIcons.make(getContext(), icon, Ui.TEXT_PRIMARY, 24));
        back.setOnClickListener(action == null ? null : v -> action.run());
        layoutTitle();
    }

    /** Small title shown once the list has scrolled (or always, see setTitleAlwaysVisible). */
    public void setTitle(CharSequence t) { title.setText(t); }

    /** Keeps the small title and the dark background on, whatever the scroll (used in select mode). */
    public void setTitleAlwaysVisible(boolean on) { titleAlways = on; apply(); }

    /** Adds an action button on the right; returns it. */
    public ImageView addAction(int icon, String desc, Runnable action) {
        ImageView b = button(getContext(), icon, desc);
        b.setOnClickListener(v -> action.run());
        b.setOnLongClickListener(v -> {
            android.widget.Toast.makeText(getContext(), desc, android.widget.Toast.LENGTH_SHORT).show();
            return true;
        });
        actions.addView(b, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        layoutTitle();
        return b;
    }

    /** Removes all action buttons. */
    public void clearActions() { actions.removeAllViews(); layoutTitle(); }

    private void layoutTitle() {
        int left = back.getVisibility() == VISIBLE ? Ui.dpi(60) : Ui.dpi(20);
        int right = Ui.dpi(12) + actions.getChildCount() * Ui.dpi(48);
        title.setPadding(left, 0, right, 0);
    }

    /** 0 = at the top of the list, 1 = the big title is gone. */
    public void setScrolled(float t) {
        t = Ease.clamp(t, 0, 1);
        if (t == scrolled) return;
        scrolled = t;
        apply();
    }

    private void apply() {
        float t = titleAlways ? 1f : scrolled;
        title.setAlpha(Ease.clamp(t * 2 - 1, 0, 1));
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float t = titleAlways ? 1f : scrolled;
        if (t <= 0.001f) return;
        bg.setAlpha(Math.round(0xFF * t));
        c.drawRect(0, 0, getWidth(), getHeight(), bg);
        line.setAlpha(Math.round(255 * Ease.clamp(t * 2 - 1, 0, 1)));
        c.drawRect(0, getHeight() - Math.max(1, Ui.dp(0.5f)), getWidth(), getHeight(), line);
    }
}
