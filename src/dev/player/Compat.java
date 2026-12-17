package dev.player;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Build;
import android.os.Environment;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;

/** Window and storage calls across Android versions. */
@SuppressWarnings("deprecation")
public final class Compat {
    private Compat() {}

    /** Android 11 or later. */
    public static final boolean R = Build.VERSION.SDK_INT >= 30;

    public static final int STATUS = 1, NAV = 2, CUTOUT = 4, IME = 8, BARS = STATUS | NAV;

    /** Space taken by the given screen parts: status bar, button bar, camera cutout, keyboard. */
    public static Rect insets(WindowInsets in, int parts) {
        if (Build.VERSION.SDK_INT >= 30) {
            int t = 0;
            if ((parts & STATUS) != 0) t |= WindowInsets.Type.statusBars();
            if ((parts & NAV) != 0) t |= WindowInsets.Type.navigationBars();
            if ((parts & CUTOUT) != 0) t |= WindowInsets.Type.displayCutout();
            if ((parts & IME) != 0) t |= WindowInsets.Type.ime();
            var v = in.getInsets(t);
            return new Rect(v.left, v.top, v.right, v.bottom);
        }
        Rect out = bars(in);
        if ((parts & STATUS) == 0) out.top = 0;
        if ((parts & NAV) == 0) out.left = out.bottom = out.right = 0;
        if (Build.VERSION.SDK_INT >= 28 && (parts & CUTOUT) != 0) {
            DisplayCutout d = in.getDisplayCutout();
            if (d != null) {
                out.left = Math.max(out.left, d.getSafeInsetLeft());
                out.top = Math.max(out.top, d.getSafeInsetTop());
                out.right = Math.max(out.right, d.getSafeInsetRight());
                out.bottom = Math.max(out.bottom, d.getSafeInsetBottom());
            }
        }
        if ((parts & IME) != 0) out.bottom = Math.max(out.bottom, in.getSystemWindowInsetBottom());
        return out;
    }

    public static int ime(WindowInsets in) {
        if (R) return in.getInsets(WindowInsets.Type.ime()).bottom;
        int all = in.getSystemWindowInsetBottom();
        return all > bars(in).bottom ? all : 0;
    }

    private static Rect bars(WindowInsets in) {
        if (in.hasStableInsets()) return new Rect(in.getStableInsetLeft(), in.getStableInsetTop(),
                in.getStableInsetRight(), in.getStableInsetBottom());
        return new Rect(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
    }

    public static WindowInsets consumed(WindowInsets in) {
        if (R) return WindowInsets.CONSUMED;
        WindowInsets result = in.consumeSystemWindowInsets().consumeStableInsets();
        return Build.VERSION.SDK_INT >= 28 ? result.consumeDisplayCutout() : result;
    }

    public static boolean locationEnabled(Context c) {
        if (Build.VERSION.SDK_INT >= 28)
            return c.getSystemService(android.location.LocationManager.class).isLocationEnabled();
        return android.provider.Settings.Secure.getInt(c.getContentResolver(),
                android.provider.Settings.Secure.LOCATION_MODE, 0) != 0;
    }

    /** Draw under the status and button bars. */
    public static void edgeToEdge(Window w) {
        if (R) { w.setDecorFitsSystemWindows(false); return; }
        View d = w.getDecorView();
        d.setSystemUiVisibility(d.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** Light icons on the status and button bars. */
    public static void lightBarIcons(Window w) {
        if (R) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) c.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            return;
        }
        View d = w.getDecorView();
        d.setSystemUiVisibility(d.getSystemUiVisibility() & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
    }

    /** Light icons on the status bar of the window that shows this view. */
    public static void lightStatusIcons(View v) {
        if (R) {
            WindowInsetsController c = v.getWindowInsetsController();
            if (c != null && (c.getSystemBarsAppearance() & WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) != 0)
                c.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
            return;
        }
        View d = v.getRootView();
        int flags = d.getSystemUiVisibility();
        if ((flags & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0)
            d.setSystemUiVisibility(flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    public static void showKeyboard(View v) {
        if (R) { WindowInsetsController c = v.getWindowInsetsController(); if (c != null) c.show(WindowInsets.Type.ime()); return; }
        InputMethodManager m = v.getContext().getSystemService(InputMethodManager.class);
        if (m != null) m.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
    }

    public static void hideKeyboard(Window w) {
        if (R) { WindowInsetsController c = w.getInsetsController(); if (c != null) c.hide(WindowInsets.Type.ime()); return; }
        InputMethodManager m = w.getContext().getSystemService(InputMethodManager.class);
        if (m != null) m.hideSoftInputFromWindow(w.getDecorView().getWindowToken(), 0);
    }

    /** Muse may move and delete music files without asking each time. */
    public static boolean allFiles(Context c) {
        if (R) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }
}
