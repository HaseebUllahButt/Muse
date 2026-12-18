package dev.player.huddle;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/** Residual calibration after Android's output timestamps, scoped to the active route. */
final class Latency {
    private final AudioManager audio;
    private final SharedPreferences prefs;
    /** Asking Android for outputs is slow and follow() needs this many times a second. Keep the last answer. */
    private volatile String cached;
    private volatile long cachedAt;
    private volatile int changes;
    private int outputType;

    Latency(Context c) {
        audio = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("huddle_latency", Context.MODE_PRIVATE);
        audio.registerAudioDeviceCallback(new android.media.AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { changes++; cached = null; }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { changes++; cached = null; }
        }, new android.os.Handler(android.os.Looper.getMainLooper()));
    }

    /** Stable id of the current output, for example "bt:Buds Pro". */
    String outputId() {
        // Recheck now and then too: the song can move to a new output a moment after it is plugged in.
        String id = cached;
        long now = android.os.SystemClock.elapsedRealtime();
        if (id != null && now - cachedAt < 5000) return id;
        int seen = changes;
        id = findOutput();
        if (seen == changes) { cachedAt = now; cached = id; }
        return id;
    }

    private String findOutput() {
        AudioDeviceInfo routed = dev.player.playback.Player.get().speakerOutput();
        AudioDeviceInfo[] outs = routed == null ? audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                : new AudioDeviceInfo[] { routed };
        outputType = routed == null ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER : routed.getType();
        String wired = null;
        for (AudioDeviceInfo d : outs) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == 26 /* BLE headset */ || t == 27 /* BLE speaker */) {
                outputType = t;
                return "bt:" + d.getProductName();
            }
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                outputType = t;
                wired = "wired";
            }
        }
        return wired != null ? wired : "speaker";
    }

    int outputType() {
        AudioDeviceInfo active = dev.player.playback.Player.get().speakerOutput();
        if (active != null) return active.getType();
        outputId();
        return outputType;
    }

    /** Name to show for the current output. */
    String outputName() {
        String id = outputId();
        if (id.startsWith("bt:")) return id.substring(3);
        return "wired".equals(id) ? "Wired headphones" : "Phone speaker";
    }

    // Keep small measured speaker corrections. Discard large legacy slider offsets.
    int extraMs() {
        int ms = prefs.getInt(outputId(), 0);
        return Math.abs(ms) <= 10 ? ms : 0;
    }
}
