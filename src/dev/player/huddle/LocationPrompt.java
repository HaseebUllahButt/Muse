package dev.player.huddle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import com.google.android.gms.common.api.ResolvableApiException;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.LocationSettingsRequest;
import com.google.android.gms.location.Priority;

/** Checks the system switch only. Muse never requests a position or location updates. */
final class LocationPrompt {
    private static final int REQUEST = 14;
    private final Activity screen;
    private final Huddle huddle;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean asked, checking;
    private int attempt;
    private AlertDialog fallback;
    private final Runnable timeout = () -> finishCheck(null);

    LocationPrompt(Activity screen, Huddle huddle) {
        this.screen = screen;
        this.huddle = huddle;
    }

    private boolean relevant() {
        return !screen.isFinishing() && !screen.isDestroyed() && screen.hasWindowFocus()
                && (huddle.role() == Huddle.IDLE || huddle.role() == Huddle.HOSTING || huddle.slowLink())
                && huddle.discovery.locationOff();
    }

    void check(boolean tapped) {
        if (!huddle.discovery.locationOff()) {
            asked = false;
            checking = false;
            main.removeCallbacks(timeout);
            if (fallback != null) fallback.dismiss();
            return;
        }
        if (checking || (asked && !tapped) || !relevant() || !huddle.discovery.nearbyAllowed()) return;
        checking = true;
        int current = ++attempt;
        main.postDelayed(timeout, 3500);
        try {
            LocationSettingsRequest request = new LocationSettingsRequest.Builder()
                    .addLocationRequest(new LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 10000).build())
                    .setAlwaysShow(true).build();
            LocationServices.getSettingsClient(screen.getApplicationContext())
                    .checkLocationSettings(request)
                    .addOnCompleteListener(task -> {
                        if (attempt == current) finishCheck(task.getException());
                    });
        } catch (RuntimeException | LinkageError unavailable) {
            finishCheck(null);
        }
    }

    private void finishCheck(Exception error) {
        if (!checking) return;
        checking = false;
        main.removeCallbacks(timeout);
        if (!relevant()) return;
        asked = true;
        if (error instanceof ResolvableApiException prompt) {
            try {
                prompt.startResolutionForResult(screen, REQUEST);
                return;
            } catch (IntentSender.SendIntentException | RuntimeException ignored) { }
        }
        fallback = new AlertDialog.Builder(screen, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Turn on Location for Huddle?")
                .setMessage("Android needs Location on to find nearby phones and connect over Wi-Fi Direct. Muse does not read your location.")
                .setPositiveButton("Open settings", (dialog, button) -> openSettings())
                .setNegativeButton("Not now", null)
                .setOnDismissListener(dialog -> fallback = null)
                .show();
    }

    private void openSettings() {
        for (String action : new String[]{ Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_SETTINGS }) {
            try {
                screen.startActivity(new Intent(action));
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        Toast.makeText(screen, "Turn on Location in your phone's quick settings.", Toast.LENGTH_LONG).show();
    }

    /** True while the check runs or a Location box is open. */
    boolean busy() { return checking || fallback != null; }

    void close() {
        checking = false;
        main.removeCallbacks(timeout);
        if (fallback != null) fallback.dismiss();
    }
}
