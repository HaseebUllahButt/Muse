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

    /**
     * Bluetooth channels carry separate packets, not one long stream. Read with a buffer that holds a
     * whole packet, and write no more than one packet at a time, so nothing is cut or lost.
     */
    @Override public InputStream input() throws IOException {
        return new java.io.BufferedInputStream(s.getInputStream(), Math.max(8192, s.getMaxReceivePacketSize()));
    }

    @Override public OutputStream output() throws IOException {
        OutputStream raw = s.getOutputStream();
        int max = s.getMaxTransmitPacketSize();
        int piece = max > 0 ? Math.min(max, 4096) : 512;
        return new OutputStream() {
            @Override public void write(int b) throws IOException { raw.write(new byte[] { (byte) b }, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                while (len > 0) {
                    int n = Math.min(len, piece);
                    raw.write(b, off, n);
                    off += n;
                    len -= n;
                }
            }
            @Override public void flush() throws IOException { raw.flush(); }
            @Override public void close() throws IOException { raw.close(); }
        };
    }
    @Override public void close() { try { s.close(); } catch (IOException ignored) { } }
    @Override public String peer() { return s.getRemoteDevice().getAddress(); }
    @Override public boolean slow() { return true; }

    /**
     * Android starts a Bluetooth link in a slow, low-power mode. A side link to the host that asks for the
     * fast mode (short gaps between packets, 2M radio speed) makes songs cross several times faster.
     * Held only while this phone is a Bluetooth guest.
     */
    private static android.bluetooth.BluetoothGatt boost;
    /** A hung Bluetooth service can block these calls for about 13 s. Keep them off the main thread, in order. */
    private static final java.util.concurrent.ExecutorService BOOST = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "huddle-bt-boost");
        t.setDaemon(true);
        return t;
    });

    static void boost(android.content.Context app, BluetoothDevice dev) { BOOST.execute(() -> boostNow(app, dev)); }

    static void unboost() { BOOST.execute(BtLink::unboostNow); }

    @SuppressLint("MissingPermission")
    private static synchronized void boostNow(android.content.Context app, BluetoothDevice dev) {
        if (boost != null && boost.getDevice().equals(dev)) return;
        unboostNow();
        try {
            boost = dev.connectGatt(app, false, new android.bluetooth.BluetoothGattCallback() {
                @Override public void onConnectionStateChange(android.bluetooth.BluetoothGatt g, int status, int state) {
                    if (state != android.bluetooth.BluetoothProfile.STATE_CONNECTED) return;
                    boolean fast = g.requestConnectionPriority(android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                    g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
                    Log.i("HuddleBle", "fast Bluetooth mode " + (fast ? "asked" : "refused"));
                }
                @Override public void onPhyUpdate(android.bluetooth.BluetoothGatt g, int tx, int rx, int status) {
                    Log.i("HuddleBle", "Bluetooth radio speed " + (tx == BluetoothDevice.PHY_LE_2M ? "2M" : "1M"));
                }
            }, BluetoothDevice.TRANSPORT_LE);
        } catch (Exception e) { Log.w("HuddleBle", "fast mode", e); boost = null; }
    }

    @SuppressLint("MissingPermission")
    private static synchronized void unboostNow() {
        if (boost == null) return;
        try { boost.disconnect(); boost.close(); } catch (Exception ignored) { }
        boost = null;
    }

    /** Guest: opens channels to the host's psm (service number). */
    @SuppressLint("MissingPermission")
    static Dialer to(android.content.Context app, BluetoothDevice dev, int psm) {
        if (android.os.Build.VERSION.SDK_INT < 29)
            return () -> { throw new IOException("Bluetooth music requires Android 10"); };
        boost(app, dev);
        return () -> {
            BtLink link = new BtLink(dev.createInsecureL2capChannel(psm));
            // The session timeout starts after dial(). A stale Bluetooth address can stall dial itself.
            Thread timeout = new Thread(() -> {
                try { Thread.sleep(4500); } catch (InterruptedException done) { return; }
                link.close();
            }, "huddle-bt-connect");
            timeout.setDaemon(true);
            timeout.start();
            try {
                link.s.connect();
                return link;
            } catch (IOException e) {
                link.close();
                throw e;
            } finally {
                timeout.interrupt();
            }
        };
    }

    /** Host: listens for guest channels. */
    static final class Listener {
        private final BluetoothServerSocket ss;
        private volatile boolean closed;
        final int psm;

        @SuppressLint("MissingPermission")
        Listener(BluetoothAdapter a, Consumer<Link> onLink) throws IOException {
            if (android.os.Build.VERSION.SDK_INT < 29) throw new IOException("Bluetooth music requires Android 10");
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
