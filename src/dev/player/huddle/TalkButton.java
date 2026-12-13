package dev.player.huddle;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.TextView;
import android.widget.Toast;

import dev.player.ui.Icons;

/** A press belongs to this view only. Never resume it after a permission prompt or lost focus. */
public final class TalkButton extends TextView implements Huddle.Listener {
    private final Huddle huddle;
    private int pointer = -1;
    private boolean holding, asked;

    public TalkButton(Context context) {
        super(context);
        huddle = Huddle.get(context);
        setGravity(Gravity.CENTER);
        setSingleLine();
        setEllipsize(TextUtils.TruncateAt.END);
        setTextSize(14);
        setTypeface(Typeface.DEFAULT_BOLD);
        setPadding(dp(18), 0, dp(18), 0);
        setCompoundDrawablePadding(dp(8));
        setFocusable(true);
        setClickable(true);
        setFilterTouchesWhenObscured(true);
        setVisibility(GONE);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        huddle.addListener(this);
        onHuddleChanged();
    }

    @Override protected void onDetachedFromWindow() {
        huddle.removeListener(this);
        stop();
        super.onDetachedFromWindow();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus) stop();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) stop();
    }

    @Override public void onHuddleChanged() {
        if (!huddle.canTalk()) {
            stop();
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        boolean live = huddle.talk.held();
        String speaker = huddle.talk.speaker();
        String label = live ? "Release to stop" : speaker.isEmpty() ? "Hold to talk" : speaker + " speaking";
        if (label.contentEquals(getText()) && live == isActivated()) return;
        setActivated(live);
        setText(label);
        setContentDescription(!live && !speaker.isEmpty() ? label + ". Hold to talk" : label);
        int ink = live ? 0xFF111111 : 0xFFFFFFFF;
        setTextColor(ink);
        setCompoundDrawablesRelativeWithIntrinsicBounds(Icons.make(getContext(), Icons.MIC, ink, 20), null, null, null);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(24));
        pill.setColor(live ? 0xFFFFFFFF : speaker.isEmpty() ? 0xD9272729 : 0xFF47474A);
        pill.setStroke(dp(1), 0x27FFFFFF);
        setBackground(pill);
    }

    private void start() {
        if (!hasWindowFocus() || !huddle.canTalk() || huddle.talk.held()) return;
        Activity a = (Activity) getContext();
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (asked && !a.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
                Toast.makeText(a, "Allow microphone access in Muse app settings.", Toast.LENGTH_LONG).show();
            else {
                asked = true;
                a.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 71);
            }
            return;
        }
        holding = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        huddle.holdToTalk();
    }

    private void stop() {
        pointer = -1;
        if (!holding) return;
        holding = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        huddle.talk.release();
    }

    @Override public boolean onFilterTouchEventForSecurity(MotionEvent event) {
        if (super.onFilterTouchEventForSecurity(event)) return true;
        stop();
        return false;
    }

    @Override protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        if (!focused && pointer < 0) stop();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pointer = e.getPointerId(0);
                start();
                break;
            case MotionEvent.ACTION_MOVE:
                int i = e.findPointerIndex(pointer);
                if (i < 0 || e.getX(i) < 0 || e.getX(i) >= getWidth()
                        || e.getY(i) < 0 || e.getY(i) >= getHeight()) stop();
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == pointer) stop();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                stop();
                break;
        }
        return true;
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER) return super.onKeyDown(key, event);
        if (event.getRepeatCount() == 0) start();
        return true;
    }

    @Override public boolean onKeyUp(int key, KeyEvent event) {
        if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER) return super.onKeyUp(key, event);
        stop();
        return true;
    }
}
