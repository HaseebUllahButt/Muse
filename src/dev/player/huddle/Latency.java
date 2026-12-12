package dev.player.huddle;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/** Residual calibration after Android's output timestamps, scoped to the active route. */
final class Latency {
    private final AudioManager audio;
    private final SharedPreferences prefs;

    Latency(Context c) {
        audio = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("huddle_latency", Context.MODE_PRIVATE);
    }

    /** Stable id of the current output, for example "bt:Buds Pro". */
    String outputId() {
        AudioDeviceInfo routed = dev.player.playback.Player.get().speakerOutput();
        AudioDeviceInfo[] outs = routed == null ? audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                : new AudioDeviceInfo[] { routed };
        String wired = null;
        for (AudioDeviceInfo d : outs) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == 26 /* BLE headset */ || t == 27 /* BLE speaker */)
                return "bt:" + d.getProductName();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET) wired = "wired";
        }
        return wired != null ? wired : "speaker";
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
