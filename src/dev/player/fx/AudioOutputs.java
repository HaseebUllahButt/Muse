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
    public static final String SPEAKER = "speaker", WIRED = "wired", USB = "usb", BT_PREFIX = "bt:";
    /** Not a real output: the shared profile used when "one profile for all devices" is on. */
    public static final String ALL = "all";
    /** Kinds, for icons. */
    public static final int KIND_SPEAKER = 0, KIND_WIRED = 1, KIND_USB = 2, KIND_BT = 3, KIND_ALL = 4;
    private static final int TYPE_BLE_HEADSET = 26, TYPE_BLE_SPEAKER = 27;   // API 31+ constants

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

    /** "speaker", "wired", "usb" or "bt:<device name>". */
    public String key() { return key; }

    /** True for wired or Bluetooth headphones. */
    public static boolean isHeadset(String key) { return key != null && !SPEAKER.equals(key); }

    /** A short name for people: "Phone speaker", "Wired headphones" or the Bluetooth device name. */
    public static String label(String key) {
        if (key == null || SPEAKER.equals(key)) return "Phone speaker";
        if (WIRED.equals(key)) return "Wired headphones";
        if (USB.equals(key)) return "USB audio";
        if (ALL.equals(key)) return "All devices";
        if (key.startsWith(BT_PREFIX)) {
            String n = key.substring(BT_PREFIX.length()).trim();
            return n.isEmpty() ? "Bluetooth" : n;
        }
        return key;
    }

    public static int kind(String key) {
        if (key == null || SPEAKER.equals(key)) return KIND_SPEAKER;
        if (WIRED.equals(key)) return KIND_WIRED;
        if (USB.equals(key)) return KIND_USB;
        if (ALL.equals(key)) return KIND_ALL;
        return KIND_BT;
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

    /** Picks the output music would use: Bluetooth, then USB, then wired, then the speaker. */
    private String compute() {
        AudioDeviceInfo[] devs;
        try { devs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS); }
        catch (RuntimeException e) { return SPEAKER; }
        String bt = null;
        boolean wired = false, usb = false;
        for (AudioDeviceInfo d : devs) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case TYPE_BLE_HEADSET:
                case TYPE_BLE_SPEAKER:
                    CharSequence n = d.getProductName();
                    bt = BT_PREFIX + (n == null ? "" : n.toString().trim());
                    break;
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    wired = true;
                    break;
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE:
                case AudioDeviceInfo.TYPE_USB_ACCESSORY:
                    usb = true;
                    break;
                default:
            }
        }
        if (bt != null) return bt;
        if (usb) return USB;
        return wired ? WIRED : SPEAKER;
    }
}
