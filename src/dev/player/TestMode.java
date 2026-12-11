package dev.player;

import android.content.Context;
import android.content.pm.ApplicationInfo;

/** Test extras sent over adb are obeyed only by test builds, never by the real app. */
public final class TestMode {
    private TestMode() {}

    /** True for a debuggable build or a side-by-side test copy (APP_ID other than dev.player). */
    public static boolean allowed(Context c) {
        return (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                || !"dev.player".equals(c.getPackageName());
    }
}
