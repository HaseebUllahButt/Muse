package dev.player.huddle;

import dev.player.huddle.core.Diag;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bluetooth Low Energy: phones find a session with no shared Wi-Fi, then swap the link details
 * in private. The host's signal holds only the room id, port and name. A guest connects,
 * both sides agree on a key (EC P-256), and the host sends its Wi-Fi addresses and the
 * Wi-Fi Direct password sealed with AES-GCM. Nothing secret goes out in the open.
 */
final class BleLink {
    private static final String TAG = "HuddleBle";
    static final UUID SERVICE = UUID.fromString("6c2f1a40-7b1e-4d5a-9a35-48d2b1f0a001");
    private static final UUID KEY_CHAR = UUID.fromString("6c2f1a40-7b1e-4d5a-9a35-48d2b1f0a002");
    private static final UUID INFO_CHAR = UUID.fromString("6c2f1a40-7b1e-4d5a-9a35-48d2b1f0a003");
    /** Guest -> host, sealed: the guest's internet addresses, so the host can open its side of the path. */
    private static final UUID CAND_CHAR = UUID.fromString("6c2f1a40-7b1e-4d5a-9a35-48d2b1f0a004");
    private static final int MAKER = 0xFFFF;       // "no company" id, used for tests and private signals

    /** What the host shares after the private exchange. */
    static final class Info {
        List<String> lan = new ArrayList<>();
        /** Direct internet link: the host's addresses ("ip:port") and the shared secret for it. */
        List<String> udp = new ArrayList<>();
        byte[] udpSecret;
        int port, psm;
        String ssid, pass;
        int freq;
    }

    interface Found { void on(String rid, String name, int port, BluetoothDevice dev); }
    interface Got { void on(Info info); }   // null = failed
    interface HostInfo {
        Info now();
        /** A guest sent its internet addresses: start opening the path to them. */
        default void guestUdp(List<String> addresses) { }
    }
    /** Guest: its own internet addresses, made just before the exchange. */
    interface Mine { List<String> udp(); }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    /**
     * Every call into the phone's Bluetooth service runs here. On some phones that service hangs and each
     * call waits about 13 s before it fails. A hang must stop only this thread, never the screen.
     */
    private final Handler bt;
    private final BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advCb;
    private boolean signalOn;
    private volatile BluetoothGattServer server;
    private final Map<String, byte[]> replies = Collections.synchronizedMap(new HashMap<>());
    /** Host: the key agreed with each guest, to open what the guest sends next. */
    private final Map<String, byte[]> keys = Collections.synchronizedMap(new HashMap<>());

    // Health of the phone's Bluetooth service (main thread only).
    private int failures;
    private long retryAt;              // elapsedRealtime; no new scan or signal before this
    private boolean stuck;
    private Runnable onHealth;
    /** Android allows 5 scan starts in 30 s per app. More starts return nothing and report no error. */
    private final java.util.ArrayDeque<Long> scanStarts = new java.util.ArrayDeque<>();
    // What the caller wants, so a scan or signal restarts by itself after a failure or a Bluetooth restart.
    private boolean scanWanted, scanForeground;
    private Found scanFound;
    private String advRid, advName;
    private int advPort;
    private HostInfo advInfo;
    private int advFailures;

    BleLink(Context c) {
        app = c.getApplicationContext();
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        android.os.HandlerThread t = new android.os.HandlerThread("huddle-bt");
        t.start();
        bt = new Handler(t.getLooper());
    }

    /** Called on the main thread when Bluetooth stops or starts answering. */
    void onHealth(Runnable r) { onHealth = r; }

    /** True if the phone's Bluetooth service does not answer. Turning Bluetooth off and on fixes it. */
    boolean stuck() { return stuck; }

    /** True if Bluetooth is on, allowed and answering. */
    boolean working() { return usable() && !stuck; }

    /** True once Android confirms that other phones can see this room over Bluetooth. */
    boolean advertising() { return signalOn && working(); }

    private static long now() { return android.os.SystemClock.elapsedRealtime(); }

    /** A Bluetooth call failed. A hang marks the service stuck at once; other failures after two in a row. */
    private void failed(String why, boolean hang) {
        failures++;
        long wait = failures < 2 && !hang ? 3000 : Math.min(120_000, 15_000L << Math.min(3, Math.max(0, failures - 2)));
        retryAt = now() + wait;
        Log.w(TAG, why + "; next try in " + wait / 1000 + " s");
        main.removeCallbacks(retry);
        main.postDelayed(retry, wait + 50);
        if (!stuck && (hang || failures >= 2)) {
            stuck = true;
            if (onHealth != null) onHealth.run();
        }
    }

    private void worked() {
        if (failures == 0 && !stuck) return;
        failures = 0;
        retryAt = 0;
        if (stuck) {
            stuck = false;
            Log.i(TAG, "Bluetooth answers again");
            if (onHealth != null) onHealth.run();
        }
    }

    /** Bluetooth came on again (also after the user restarts it): forget old failures and start over. */
    void cameOn() {
        boolean was = stuck;
        failures = 0;
        retryAt = 0;
        stuck = false;
        scanStarts.clear();
        advFailures = 0;
        if (was && onHealth != null) onHealth.run();
    }

    /**
     * Bluetooth is turning off. Android drops scans, signals and links without a callback,
     * so forget them here. What the caller wants stays, and starts again when Bluetooth comes on.
     */
    void wentOff() {
        ScanCallback cb = scanCb;
        scanCb = null;
        BluetoothLeScanner sc = scanner;
        if (cb != null && sc != null) call("stop scan", () -> sc.stopScan(cb), false);
        if (advCb != null || server != null || advertiser != null) dropSignal();
        Contact pending = nearby;
        if (pending != null) pending.finish(null);
    }

    private final Runnable retry = () -> {
        if (scanWanted && scanCb == null) startScan(scanForeground, scanFound);
        if (advRid != null && advCb == null) advertise(advRid, advPort, advName, advInfo);
    };

    private void call(String what, Runnable r, boolean watch) { call(what, r, watch, null, null); }

    /**
     * Runs a Bluetooth call off the main thread. A call that takes more than 4 s means the
     * Bluetooth service hangs. watch=false for clean-up calls that must not change the health.
     * onOk and onHang run on the main thread.
     */
    @SuppressLint("MissingPermission")
    private void call(String what, Runnable r, boolean watch, Runnable onOk, Runnable onHang) {
        boolean[] hung = { false };
        Runnable hang = () -> {
            hung[0] = true;
            if (onHang != null) onHang.run();
            failed(what + " does not answer", true);
        };
        if (watch) main.postDelayed(hang, 4000);
        bt.post(() -> {
            boolean ok = true;
            try { r.run(); } catch (RuntimeException e) { ok = false; Log.w(TAG, what, e); }
            boolean fine = ok;
            main.post(() -> {
                if (!watch) return;
                main.removeCallbacks(hang);
                if (hung[0]) return;
                if (!fine) {
                    if (onHang != null) onHang.run();
                    failed(what + " failed", false);
                } else if (onOk != null) onOk.run();
            });
        });
    }

    /** Why Bluetooth cannot be used now, or null if it can. */
    String whyNot() {
        if (adapter == null) return "no Bluetooth on this phone";
        if (!adapter.isEnabled()) return "Bluetooth is off";
        if (!app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return "no Bluetooth Low Energy";
        return usable() ? null : "permission missing";
    }

    /** True if the phone has Bluetooth but it is switched off. */
    boolean off() { return adapter != null && !adapter.isEnabled(); }

    /** Switches Bluetooth on without a prompt. Android 13 and later do not allow this: returns false. */
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    boolean turnOn() {
        if (adapter == null || adapter.isEnabled() || Build.VERSION.SDK_INT >= 33) return false;
        try { return adapter.enable(); }
        catch (SecurityException e) { return false; }
    }

    /** True if Bluetooth is on and the app may use it. */
    boolean usable() {
        if (adapter == null || !adapter.isEnabled()) return false;
        if (!app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return false;
        if (Build.VERSION.SDK_INT >= 31) {
            for (String p : new String[] { "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT",
                    "android.permission.BLUETOOTH_ADVERTISE" })
                if (app.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
            return true;
        }
        return app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Bluetooth permissions this Android version needs (empty on Android 10 and 11: location covers it). */
    static String[] permissions() {
        if (Build.VERSION.SDK_INT < 31) return new String[0];
        return new String[] { "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT",
                "android.permission.BLUETOOTH_ADVERTISE" };
    }

    // ---- Guest: look for hosts ----

    @SuppressLint("MissingPermission")
    void startScan(boolean foreground, Found found) {
        main.removeCallbacks(stopIdleScan);
        if (scanCb != null && foreground != scanForeground) stopRadioScan();
        scanWanted = true;
        scanForeground = foreground;
        scanFound = found;
        if (scanCb != null) return;
        if (!usable()) { Log.i(TAG, "not looking over Bluetooth: " + whyNot()); return; }
        long t = now();
        if (t < retryAt) return;                         // retry runs when the wait ends
        while (!scanStarts.isEmpty() && t - scanStarts.peekFirst() > 30_000) scanStarts.pollFirst();
        if (scanStarts.size() >= 5) {
            long wait = scanStarts.peekFirst() + 30_500 - t;
            main.removeCallbacks(retry);
            main.postDelayed(retry, wait);
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        scanStarts.addLast(t);
        BluetoothLeScanner sc = scanner;
        ScanCallback cb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                if (r.getScanRecord() == null || (foreground &&
                        android.os.SystemClock.elapsedRealtimeNanos() - r.getTimestampNanos() > 3_000_000_000L)) return;
                byte[] d = r.getScanRecord().getManufacturerSpecificData(MAKER);
                if (d == null || d.length < 10) return;
                String rid = new String(d, 0, 8, StandardCharsets.US_ASCII);
                int port = (d[8] & 0xff) << 8 | (d[9] & 0xff);
                String name = new String(d, 10, d.length - 10, StandardCharsets.UTF_8);
                main.post(() -> {
                    if (this != scanCb || !scanWanted) return;
                    worked();
                    if (scanFound != null) scanFound.on(rid, name, port, r.getDevice());
                });
            }
            @Override public void onScanFailed(int code) {
                Diag.log("Bluetooth", "scan failed " + code);
                main.post(() -> {
                    if (this != scanCb || code == SCAN_FAILED_ALREADY_STARTED) return;
                    scanCb = null;
                    if (code == 6) {                     // SCAN_FAILED_SCANNING_TOO_FREQUENTLY
                        main.removeCallbacks(retry);
                        main.postDelayed(retry, 30_500);
                    } else if (code != SCAN_FAILED_FEATURE_UNSUPPORTED) {
                        failed("Bluetooth scan failed " + code, false);
                    }
                });
            }
        };
        scanCb = cb;
        // Listen continuously while the user is looking. Background recovery can take longer.
        ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build();
        ScanSettings s = new ScanSettings.Builder().setScanMode(foreground
                ? ScanSettings.SCAN_MODE_LOW_LATENCY : ScanSettings.SCAN_MODE_BALANCED).build();
        call("Bluetooth scan", () -> sc.startScan(Collections.singletonList(f), s, cb), true,
                // A scan that registers quickly and reports no failure means the service answers.
                () -> main.postDelayed(() -> { if (scanCb == cb) worked(); }, 1500),
                // Drop a scan that hangs. The stop waits behind the start, so a late start is undone.
                () -> { if (scanCb == cb) { scanCb = null; call("stop scan", () -> sc.stopScan(cb), false); } });
    }

    private final Runnable stopIdleScan = this::stopRadioScan;

    void stopScan() {
        scanWanted = false;
        scanFound = null;
        // Drop results now. Reuse the radio across refreshes and brief screen changes.
        // Six separate foreground starts then take more than Android's 30 second window.
        main.removeCallbacks(stopIdleScan);
        if (scanCb != null) main.postDelayed(stopIdleScan, scanForeground ? 6200 : 0);
    }

    @SuppressLint("MissingPermission")
    private void stopRadioScan() {
        ScanCallback cb = scanCb;
        if (cb == null) return;
        scanCb = null;
        BluetoothLeScanner sc = scanner;
        if (sc != null) call("stop scan", () -> sc.stopScan(cb), false);
    }

    // One live exchange for one room and one tap. Never send guest addresses before the tap.
    // The link stays warm for WARM_MS. A reply older than FRESH_MS is read again on the same link,
    // because the host adds details (such as the Direct password) a few seconds after it starts.
    private static final long WARM_MS = 12000, FRESH_MS = 4000;
    private Contact nearby;

    void prepare(BluetoothDevice dev, String rid, int port) {
        if (nearby != null || !usable()) return;
        nearby = new Contact(dev, rid, port);
        nearby.connect();
    }

    /** True while a prepared Bluetooth link to this phone is open. Some phones stop their signal while linked. */
    boolean linkedTo(BluetoothDevice dev) {
        Contact c = nearby;
        return c != null && !c.done && c.dev.equals(dev);
    }

    void cancelPreparation() {
        Contact pending = nearby;
        if (pending == null) return;
        // Join stops the scanner immediately before taking this connection.
        main.post(() -> { if (nearby == pending) pending.finish(null); });
    }

    void fetch(BluetoothDevice dev, String rid, int port, Mine mine, Got got) {
        if (!usable()) { got.on(null); return; }
        Contact contact = nearby;
        nearby = null;
        if (contact != null && contact.dev.equals(dev) && rid.equals(contact.rid)
                && port == contact.port && !contact.done) {
            contact.request(mine, info -> {
                if (info != null) got.on(info);
                else fresh(dev, mine, got);
            });
            return;
        }
        if (contact != null) contact.finish(null);
        fresh(dev, mine, got);
    }

    private void fresh(BluetoothDevice dev, Mine mine, Got got) {
        if (!usable()) { got.on(null); return; }
        Contact contact = new Contact(dev, null, 0);
        contact.connect();
        contact.request(mine, got);
    }

    @SuppressLint("MissingPermission")
    private final class Contact extends BluetoothGattCallback {
        final BluetoothDevice dev;
        private BluetoothGatt gatt;
        private BluetoothGattCharacteristic key;
        private KeyPair pair;
        private Mine mine;
        private Got callback;
        private Info reply;
        private boolean done;
        private final Runnable fail = () -> finish(null);

        final String rid;
        final int port;
        private byte[] sealedReply;
        private long repliedAt;

        Contact(BluetoothDevice dev, String rid, int port) {
            this.dev = dev;
            this.rid = rid;
            this.port = port;
        }

        void connect() {
            main.postDelayed(fail, WARM_MS);
            bt.post(() -> {
                BluetoothGatt g = null;
                try { g = dev.connectGatt(app, false, this, BluetoothDevice.TRANSPORT_LE); }
                catch (RuntimeException e) { Log.w(TAG, "private exchange unavailable", e); }
                BluetoothGatt opened = g;
                main.post(() -> {
                    if (done) { if (opened != null) close(opened); return; }
                    gatt = opened;
                    if (opened == null) finish(null);
                });
            });
        }

        /** Runs one Bluetooth step off the main thread. false or an error ends the exchange with orElse. */
        private void step(java.util.function.BooleanSupplier f, Info orElse) {
            bt.post(() -> {
                boolean ok;
                try { ok = f.getAsBoolean(); } catch (RuntimeException e) { ok = false; }
                if (!ok) main.post(() -> finish(orElse));
            });
        }

        void request(Mine mine, Got got) {
            if (done) { got.on(null); return; }
            this.mine = mine;
            callback = got;
            main.removeCallbacks(fail);
            main.postDelayed(fail, 4500);
            if (reply != null && now() - repliedAt >= FRESH_MS) {
                reply = null;
                sealedReply = null;
                pair = null;
            }
            if (reply != null) deliver();
            else sendKey();
        }

        private void sendKey() {
            if (done || key == null || pair != null || gatt == null) return;
            try { pair = newKeys(); } catch (Exception e) { finish(null); return; }
            BluetoothGatt g = gatt;
            BluetoothGattCharacteristic k = key;
            byte[] mineKey = pair.getPublic().getEncoded();
            step(() -> {
                k.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                k.setValue(mineKey);
                return g.writeCharacteristic(k);
            }, null);
        }

        @Override public void onConnectionStateChange(BluetoothGatt link, int status, int state) {
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                main.post(fail);
            } else if (state == BluetoothProfile.STATE_CONNECTED) {
                link.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                if (!link.requestMtu(517) && !link.discoverServices()) main.post(fail);
            }
        }

        @Override public void onMtuChanged(BluetoothGatt link, int mtu, int status) {
            if (!link.discoverServices()) main.post(fail);
        }

        @Override public void onServicesDiscovered(BluetoothGatt link, int status) {
            main.post(() -> {
                if (done) return;
                if (gatt == null) gatt = link;           // the connect result can arrive after this
                BluetoothGattService service = link.getService(SERVICE);
                key = service == null ? null : service.getCharacteristic(KEY_CHAR);
                if (key == null) finish(null);
                else sendKey();
            });
        }

        @Override public void onCharacteristicWrite(BluetoothGatt link, BluetoothGattCharacteristic c, int status) {
            main.post(() -> {
                if (done) return;
                if (CAND_CHAR.equals(c.getUuid())) { finish(reply); return; }
                BluetoothGattService service = link.getService(SERVICE);
                BluetoothGattCharacteristic info = service == null ? null : service.getCharacteristic(INFO_CHAR);
                if (status != BluetoothGatt.GATT_SUCCESS || info == null) finish(null);
                else step(() -> link.readCharacteristic(info), null);
            });
        }

        @Override public void onCharacteristicRead(BluetoothGatt link, BluetoothGattCharacteristic c, int status) {
            byte[] value = c.getValue();
            main.post(() -> {
                if (done) return;
                reply = status == BluetoothGatt.GATT_SUCCESS ? open(pair, value) : null;
                if (reply == null || port != 0 && reply.port != port) { finish(null); return; }
                sealedReply = value;
                repliedAt = now();
                if (callback != null) deliver();
            });
        }

        private void deliver() {
            if (rid == null) { sendAddresses(); return; }
            // A warm read can beat the guest's public address lookup. Let routes start
            // now and send addresses on this same link while they run.
            Got got = callback;
            callback = null;
            got.on(reply);
            main.postDelayed(this::sendAddresses, 300);
        }

        private void sendAddresses() {
            if (done) return;
            BluetoothGatt link = gatt;
            BluetoothGattService service = link.getService(SERVICE);
            BluetoothGattCharacteristic cand = service == null ? null : service.getCharacteristic(CAND_CHAR);
            List<String> my = mine == null ? null : mine.udp();
            if (reply != null && cand != null && my != null && !my.isEmpty()) {
                byte[] sealed = sealFor(pair, sealedReply, new JSONArray(my).toString());
                if (sealed != null) {
                    Info got = reply;
                    step(() -> {
                        cand.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                        cand.setValue(sealed);
                        return link.writeCharacteristic(cand);
                    }, got);
                    return;
                }
            }
            finish(reply);
        }

        void finish(Info info) {
            if (done) return;
            done = true;
            if (nearby == this) nearby = null;
            main.removeCallbacks(fail);
            if (gatt != null) close(gatt);
            if (callback != null) callback.on(info);
        }

        private void close(BluetoothGatt g) {
            bt.post(() -> { try { g.disconnect(); g.close(); } catch (RuntimeException ignored) { } });
        }
    }

    // ---- Host: be found, answer guests ----

    @SuppressLint("MissingPermission")
    void advertise(String rid, int port, String name, HostInfo info) {
        advRid = rid;
        advPort = port;
        advName = name;
        advInfo = info;
        if (advCb != null) return;
        if (!usable()) { Log.i(TAG, "no Bluetooth signal: " + whyNot()); return; }
        if (now() < retryAt) return;                     // retry runs when the wait ends
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { Log.i(TAG, "this phone cannot send Bluetooth signals"); return; }
        BluetoothLeAdvertiser ad = advertiser;
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        BluetoothGattServerCallback serve = new BluetoothGattServerCallback() {
            @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int req, BluetoothGattCharacteristic c,
                                                               boolean prepared, boolean needReply, int off, byte[] v) {
                BluetoothGattServer server = BleLink.this.server;
                if (server == null) return;
                if (CAND_CHAR.equals(c.getUuid())) {
                    List<String> theirs = openCandidates(keys.get(d.getAddress()), v);
                    if (theirs != null) info.guestUdp(theirs);
                    if (needReply) server.sendResponse(d, req, theirs != null ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE, 0, null);
                    return;
                }
                byte[][] keyOut = new byte[1][];
                byte[] reply = KEY_CHAR.equals(c.getUuid()) ? seal(v, info.now(), keyOut) : null;
                if (reply != null) { replies.put(d.getAddress(), reply); keys.put(d.getAddress(), keyOut[0]); }
                if (needReply) server.sendResponse(d, req, reply != null ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE, 0, null);
            }
            @Override public void onCharacteristicReadRequest(BluetoothDevice d, int req, int off, BluetoothGattCharacteristic c) {
                BluetoothGattServer server = BleLink.this.server;
                if (server == null) return;
                byte[] all = replies.get(d.getAddress());
                if (all == null || off > all.length) { server.sendResponse(d, req, BluetoothGatt.GATT_FAILURE, off, null); return; }
                server.sendResponse(d, req, BluetoothGatt.GATT_SUCCESS, off, Arrays.copyOfRange(all, off, all.length));
            }
            @Override public void onConnectionStateChange(BluetoothDevice d, int status, int state) {
                if (state == BluetoothProfile.STATE_DISCONNECTED) { replies.remove(d.getAddress()); keys.remove(d.getAddress()); }
            }
        };

        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(nameBytes.length, 17);        // the whole signal must fit in 31 bytes
        while (n > 0 && n < nameBytes.length && (nameBytes[n] & 0xC0) == 0x80) n--;   // do not cut a letter in half
        byte[] d = new byte[10 + n];
        System.arraycopy(rid.getBytes(StandardCharsets.US_ASCII), 0, d, 0, 8);
        d[8] = (byte) (port >> 8);
        d[9] = (byte) port;
        System.arraycopy(nameBytes, 0, d, 10, n);
        AdvertiseSettings set = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true).setTimeout(0).build();
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build();
        AdvertiseData resp = new AdvertiseData.Builder().addManufacturerData(MAKER, d).build();
        AdvertiseCallback cb = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings s) {
                Log.i(TAG, "sending Bluetooth signal");
                main.post(() -> { if (advCb == this) { signalOn = true; advFailures = 0; worked(); } });
            }
            @Override public void onStartFailure(int code) {
                Diag.log("Bluetooth", "signal failed " + code);
                main.post(() -> {
                    if (advCb != this || code == ADVERTISE_FAILED_ALREADY_STARTED) return;
                    dropSignal();
                    // Too large or not supported cannot change. Busy or internal errors can clear: try again later.
                    if (code == ADVERTISE_FAILED_DATA_TOO_LARGE || code == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) return;
                    long wait = Math.min(60_000, 5000L << Math.min(4, advFailures++));
                    main.removeCallbacks(retry);
                    main.postDelayed(retry, wait);
                });
            }
        };
        advCb = cb;
        call("Bluetooth signal", () -> {
            BluetoothGattServer g = bm == null ? null : bm.openGattServer(app, serve);
            if (g != null) {
                BluetoothGattService s = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
                s.addCharacteristic(new BluetoothGattCharacteristic(KEY_CHAR, BluetoothGattCharacteristic.PROPERTY_WRITE,
                        BluetoothGattCharacteristic.PERMISSION_WRITE));
                s.addCharacteristic(new BluetoothGattCharacteristic(INFO_CHAR, BluetoothGattCharacteristic.PROPERTY_READ,
                        BluetoothGattCharacteristic.PERMISSION_READ));
                s.addCharacteristic(new BluetoothGattCharacteristic(CAND_CHAR, BluetoothGattCharacteristic.PROPERTY_WRITE,
                        BluetoothGattCharacteristic.PERMISSION_WRITE));
                server = g;
                g.addService(s);
            }
            // Without the service, guests can still see the signal and join over shared Wi-Fi.
            ad.startAdvertising(set, data, resp, cb);
        }, true, null, () -> { if (advCb == cb) dropSignal(); });
    }

    /** Forgets the current signal and service, and asks Android to stop them in the background. */
    private void dropSignal() {
        AdvertiseCallback a = advCb;
        advCb = null;
        signalOn = false;
        BluetoothLeAdvertiser ad = advertiser;
        // Read the service on the Bluetooth thread: a start that is still running there sets it first.
        call("stop signal", () -> {
            if (a != null && ad != null) try { ad.stopAdvertising(a); } catch (RuntimeException ignored) { }
            BluetoothGattServer s = server;
            server = null;
            if (s != null) s.close();
        }, false);
        replies.clear();
        keys.clear();
    }

    void stopAdvertise() {
        advRid = null;
        advInfo = null;
        advFailures = 0;
        dropSignal();
    }

    // ---- Private exchange ----

    private static KeyPair newKeys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(256);
        return g.generateKeyPair();
    }

    /** Host: guest key in, sealed reply out: [len][host key][12-byte nonce][sealed JSON]. */
    private static byte[] seal(byte[] guestKey, Info info, byte[][] keyOut) {
        try {
            if (guestKey == null || guestKey.length < 32 || guestKey.length > 200 || info == null) return null;
            KeyPair kp = newKeys();
            byte[] mine = kp.getPublic().getEncoded();
            byte[] key = agree(kp, guestKey);
            keyOut[0] = key;
            JSONObject j = new JSONObject();
            if (!info.udp.isEmpty()) { j.put("udp", new JSONArray(info.udp)); j.put("us", android.util.Base64.encodeToString(info.udpSecret, android.util.Base64.NO_WRAP)); }
            j.put("lan", new JSONArray(info.lan));
            j.put("port", info.port);
            j.put("psm", info.psm);
            if (info.ssid != null) { j.put("ssid", info.ssid); j.put("pass", info.pass); j.put("freq", info.freq); }
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ct = c.doFinal(j.toString().getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[1 + mine.length + 12 + ct.length];
            out[0] = (byte) mine.length;
            System.arraycopy(mine, 0, out, 1, mine.length);
            System.arraycopy(nonce, 0, out, 1 + mine.length, 12);
            System.arraycopy(ct, 0, out, 13 + mine.length, ct.length);
            return out;
        } catch (Exception e) {
            Log.w(TAG, "seal", e);
            return null;
        }
    }

    /** Guest: opens the host's reply. */
    private static Info open(KeyPair kp, byte[] v) {
        try {
            int kl = v[0] & 0xff;
            byte[] hostKey = Arrays.copyOfRange(v, 1, 1 + kl);
            byte[] nonce = Arrays.copyOfRange(v, 1 + kl, 13 + kl);
            byte[] ct = Arrays.copyOfRange(v, 13 + kl, v.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(agree(kp, hostKey), "AES"), new GCMParameterSpec(128, nonce));
            JSONObject j = new JSONObject(new String(c.doFinal(ct), StandardCharsets.UTF_8));
            Info info = new Info();
            JSONArray lan = j.optJSONArray("lan");
            for (int i = 0; lan != null && i < lan.length(); i++) info.lan.add(lan.getString(i));
            info.port = j.optInt("port");
            info.psm = j.optInt("psm");
            info.ssid = j.optString("ssid", null);
            info.pass = j.optString("pass", null);
            info.freq = j.optInt("freq");
            JSONArray udp = j.optJSONArray("udp");
            for (int i = 0; udp != null && i < udp.length(); i++) info.udp.add(udp.getString(i));
            String us = j.optString("us", "");
            if (!us.isEmpty()) info.udpSecret = android.util.Base64.decode(us, android.util.Base64.NO_WRAP);
            return info;
        } catch (Exception e) {
            Log.w(TAG, "open", e);
            return null;
        }
    }

    /** Guest: seals text for the host with the key from the host's reply v. [12-byte nonce][sealed]. */
    private static byte[] sealFor(KeyPair kp, byte[] v, String text) {
        try {
            int kl = v[0] & 0xff;
            byte[] key = agree(kp, Arrays.copyOfRange(v, 1, 1 + kl));
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ct = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(nonce, 0, out, 0, 12);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return out.length <= 240 ? out : null;
        } catch (Exception e) { return null; }
    }

    /** Host: opens a guest's sealed address list. Null if it is not from that guest. */
    private static List<String> openCandidates(byte[] key, byte[] v) {
        try {
            if (key == null || v == null || v.length < 29) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(v, 0, 12)));
            JSONArray a = new JSONArray(new String(c.doFinal(Arrays.copyOfRange(v, 12, v.length)), StandardCharsets.UTF_8));
            List<String> out = new ArrayList<>();
            for (int i = 0; i < a.length() && i < 8; i++) out.add(a.getString(i));
            return out;
        } catch (Exception e) { return null; }
    }

    private static byte[] agree(KeyPair mine, byte[] theirs) throws Exception {
        PublicKey pk = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(theirs));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(mine.getPrivate());
        ka.doPhase(pk, true);
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        d.update(ka.generateSecret());
        d.update("huddle-ble-1".getBytes(StandardCharsets.US_ASCII));
        return d.digest();
    }

    /**
     * Host: opens a Bluetooth channel listener for guests with no Wi-Fi path, off the main thread.
     * done gets the listener on the main thread, or null if it is not possible.
     */
    @SuppressLint("MissingPermission")
    void listen(java.util.function.Consumer<dev.player.huddle.core.Link> onLink, java.util.function.Consumer<BtLink.Listener> done) {
        if (!usable()) { done.accept(null); return; }
        bt.post(() -> {
            BtLink.Listener l = null;
            try { l = new BtLink.Listener(adapter, onLink); }
            catch (Exception e) { Log.w(TAG, "no Bluetooth channel", e); }
            BtLink.Listener opened = l;
            main.post(() -> done.accept(opened));
        });
    }

    /** This phone's local IPv4 addresses (Wi-Fi, hotspot, Wi-Fi Direct); not mobile data or VPN. */
    static List<String> localAddresses() {
        ArrayList<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || n.startsWith("rmnet") || n.startsWith("ccmni")
                        || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) out.add(a.getHostAddress());
            }
        } catch (Exception ignored) { }
        return out;
    }
}
