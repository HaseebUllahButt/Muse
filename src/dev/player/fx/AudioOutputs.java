package dev.player.fx;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;

/**
 * Knows where sound goes right now: the speaker, wired headphones or a Bluetooth device (by name).
 * Tells listeners when that changes. Main thread only.
 */
public final class AudioOutputs {
    public static final String SPEAKER = "speaker", WIRED = "wired", BT_PREFIX = "bt:";

    public interface Listener {
        /** The output changed from oldKey to newKey (see key()). */
        void onOutputChanged(String oldKey, String newKey);
    }

    private static AudioOutputs instance;
    private final AudioManager audio;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private String key;
    private boolean registered;

    private AudioOutputs(Context c) {
        audio = c.getApplicationContext().getSystemService(AudioManager.class);
        key = compute();
    }

    public static AudioOutputs get(Context c) {
        if (instance == null) instance = new AudioOutputs(c);
        return instance;
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
        if (!registered) {
            registered = true;
            audio.registerAudioDeviceCallback(callback, new Handler(Looper.getMainLooper()));
        }
    }

    public void removeListener(Listener l) { listeners.remove(l); }

    /** "speaker", "wired" or "bt:<device name>". */
    public String key() { return key; }

    /** True for wired or Bluetooth headphones. */
    public static boolean isHeadset(String key) { return key != null && !SPEAKER.equals(key); }

    /** A short name for people: "Phone speaker", "Wired headphones" or the Bluetooth device name. */
    public static String label(String key) {
        if (key == null || SPEAKER.equals(key)) return "Phone speaker";
        if (WIRED.equals(key)) return "Wired headphones";
        if (key.startsWith(BT_PREFIX)) {
            String n = key.substring(BT_PREFIX.length()).trim();
            return n.isEmpty() ? "Bluetooth" : n;
        }
        return key;
    }

    private final AudioDeviceCallback callback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refresh(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refresh(); }
    };

    private void refresh() {
        String k = compute();
        if (k.equals(key)) return;
        String old = key;
        key = k;
        for (Listener l : new ArrayList<>(listeners)) l.onOutputChanged(old, k);
    }

    /** Picks the output music would use: Bluetooth beats wired beats speaker. */
    private String compute() {
        AudioDeviceInfo[] devs;
        try { devs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS); }
        catch (RuntimeException e) { return SPEAKER; }
        String bt = null;
        boolean wired = false;
        for (AudioDeviceInfo d : devs) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                    CharSequence n = d.getProductName();
                    bt = BT_PREFIX + (n == null ? "" : n.toString());
                    break;
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                    wired = true;
                    break;
                default:
            }
        }
        if (bt != null) return bt;
        return wired ? WIRED : SPEAKER;
    }
}
