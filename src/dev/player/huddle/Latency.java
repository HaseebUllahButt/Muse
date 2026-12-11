package dev.player.huddle;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/**
 * Extra sound delay of the current output (phone speaker, wired, each Bluetooth headphone).
 * The user sets it with the "earlier / later" slider; it is saved per output.
 */
final class Latency {
    private final AudioManager audio;
    private final SharedPreferences prefs;

    Latency(Context c) {
        audio = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("huddle_latency", Context.MODE_PRIVATE);
    }

    /** Stable id of the current output, for example "bt:Buds Pro". */
    String outputId() {
        AudioDeviceInfo[] outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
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

    boolean isBluetooth() { return outputId().startsWith("bt:"); }

    /** Extra delay in ms for the current output (positive = sound comes out late). */
    int extraMs() { return prefs.getInt(outputId(), 0); }

    void setExtraMs(int ms) { prefs.edit().putInt(outputId(), ms).apply(); }
}
