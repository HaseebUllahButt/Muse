package dev.player.huddle;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

import dev.player.huddle.core.Link;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

/**
 * Last-resort link over Bluetooth (an L2CAP channel, Android 10+), for when no Wi-Fi path works.
 * Slow (about 0.3-1 Mbps), so guests on it get small Opus copies of every song.
 * The Huddle lock (Secure) runs on top, as on Wi-Fi.
 */
final class BtLink implements Link {
    private final BluetoothSocket s;

    BtLink(BluetoothSocket s) { this.s = s; }

    @Override public InputStream input() throws IOException { return s.getInputStream(); }
    @Override public OutputStream output() throws IOException { return s.getOutputStream(); }
    @Override public void close() { try { s.close(); } catch (IOException ignored) { } }
    @Override public String peer() { return s.getRemoteDevice().getAddress(); }
    @Override public boolean slow() { return true; }

    /** Guest: opens channels to the host's psm (service number). */
    @SuppressLint("MissingPermission")
    static Dialer to(BluetoothDevice dev, int psm) {
        return () -> {
            BluetoothSocket s = dev.createInsecureL2capChannel(psm);
            s.connect();
            return new BtLink(s);
        };
    }

    /** Host: listens for guest channels. */
    static final class Listener {
        private final BluetoothServerSocket ss;
        private volatile boolean closed;
        final int psm;

        @SuppressLint("MissingPermission")
        Listener(BluetoothAdapter a, Consumer<Link> onLink) throws IOException {
            ss = a.listenUsingInsecureL2capChannel();
            psm = ss.getPsm();
            Thread t = new Thread(() -> {
                while (!closed) {
                    try { onLink.accept(new BtLink(ss.accept())); }
                    catch (IOException e) { if (!closed) Log.w("HuddleBle", "accept", e); break; }
                }
            }, "huddle-bt-accept");
            t.setDaemon(true);
            t.start();
        }

        void close() {
            closed = true;
            try { ss.close(); } catch (IOException ignored) { }
        }
    }
}
