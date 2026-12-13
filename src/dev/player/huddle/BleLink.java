package dev.player.huddle;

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
    private final BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advCb;
    private BluetoothGattServer server;
    private final Map<String, byte[]> replies = Collections.synchronizedMap(new HashMap<>());
    /** Host: the key agreed with each guest, to open what the guest sends next. */
    private final Map<String, byte[]> keys = Collections.synchronizedMap(new HashMap<>());

    BleLink(Context c) {
        app = c.getApplicationContext();
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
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

    /** Bluetooth permissions this Android version needs (empty on Android 11: location covers it). */
    static String[] permissions() {
        if (Build.VERSION.SDK_INT < 31) return new String[0];
        return new String[] { "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT",
                "android.permission.BLUETOOTH_ADVERTISE" };
    }

    // ---- Guest: look for hosts ----

    @SuppressLint("MissingPermission")
    void startScan(boolean foreground, Found found) {
        if (scanCb != null) return;
        if (!usable()) { Log.i(TAG, "not looking over Bluetooth: " + whyNot()); return; }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                if (r.getScanRecord() == null) return;
                byte[] d = r.getScanRecord().getManufacturerSpecificData(MAKER);
                if (d == null || d.length < 10) return;
                String rid = new String(d, 0, 8, StandardCharsets.US_ASCII);
                int port = (d[8] & 0xff) << 8 | (d[9] & 0xff);
                String name = new String(d, 10, d.length - 10, StandardCharsets.UTF_8);
                main.post(() -> {
                    if (this == scanCb) found.on(rid, name, port, r.getDevice());
                });
            }
            @Override public void onScanFailed(int code) {
                Log.w(TAG, "scan failed " + code);
                main.post(() -> { if (this == scanCb) scanCb = null; });
            }
        };
        // Listen continuously while the user is looking. Background recovery can take longer.
        ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build();
        ScanSettings s = new ScanSettings.Builder().setScanMode(foreground
                ? ScanSettings.SCAN_MODE_LOW_LATENCY : ScanSettings.SCAN_MODE_BALANCED).build();
        try { scanner.startScan(Collections.singletonList(f), s, scanCb); }
        catch (Exception e) { Log.w(TAG, "scan", e); scanCb = null; }
    }

    @SuppressLint("MissingPermission")
    void stopScan() {
        if (scanCb == null) return;
        try { scanner.stopScan(scanCb); } catch (Exception ignored) { }
        scanCb = null;
    }

    /** Connects to the host over Bluetooth and gets its link details in private. */
    @SuppressLint("MissingPermission")
    void fetch(BluetoothDevice dev, Got got) { fetch(dev, null, got); }

    void fetch(BluetoothDevice dev, Mine mine, Got got) {
        if (!usable()) { got.on(null); return; }
        final KeyPair kp;
        try { kp = newKeys(); } catch (Exception e) { got.on(null); return; }
        final boolean[] done = { false };
        final BluetoothGatt[] g = new BluetoothGatt[1];
        Runnable fail = () -> {
            if (done[0]) return;
            done[0] = true;
            if (g[0] != null) { try { g[0].disconnect(); g[0].close(); } catch (Exception ignored) { } }
            got.on(null);
        };
        BluetoothGattCallback callback = new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt gatt, int status, int state) {
                if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                    main.post(fail);
                } else if (state == BluetoothProfile.STATE_CONNECTED) {
                    // Short connection intervals and one read for the encrypted address list.
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                    if (!gatt.requestMtu(517) && !gatt.discoverServices()) main.post(fail);
                }
            }
            @Override public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
                if (!gatt.discoverServices()) main.post(fail);
            }
            @Override public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                BluetoothGattService s = gatt.getService(SERVICE);
                BluetoothGattCharacteristic k = s == null ? null : s.getCharacteristic(KEY_CHAR);
                if (k == null) { main.post(fail); return; }
                k.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                k.setValue(kp.getPublic().getEncoded());
                if (!gatt.writeCharacteristic(k)) main.post(fail);
            }
            @Override public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic c, int status) {
                if (CAND_CHAR.equals(c.getUuid())) { finish(gatt, got1); return; }
                BluetoothGattCharacteristic i = gatt.getService(SERVICE).getCharacteristic(INFO_CHAR);
                if (status != BluetoothGatt.GATT_SUCCESS || i == null || !gatt.readCharacteristic(i)) main.post(fail);
            }
            private Info got1;
            @Override public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic c, int status) {
                byte[] v = c.getValue();
                Info info = status == BluetoothGatt.GATT_SUCCESS ? open(kp, v) : null;
                // Send our own internet addresses back, sealed with the same key, then finish.
                BluetoothGattCharacteristic cand = gatt.getService(SERVICE).getCharacteristic(CAND_CHAR);
                List<String> my = mine == null ? null : mine.udp();
                if (info != null && cand != null && my != null && !my.isEmpty() && got1 == null) {
                    got1 = info;
                    byte[] sealed = sealFor(kp, v, new JSONArray(my).toString());
                    if (sealed != null) {
                        cand.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                        cand.setValue(sealed);
                        if (gatt.writeCharacteristic(cand)) return;      // finish in onCharacteristicWrite
                    }
                }
                finish(gatt, info);
            }
            private void finish(BluetoothGatt gatt, Info info) {
                main.post(() -> {
                    if (done[0]) return;
                    done[0] = true;
                    main.removeCallbacks(fail);
                    try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) { }
                    got.on(info);
                });
            }
        };
        try { g[0] = dev.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE); }
        catch (RuntimeException e) { Log.w(TAG, "private exchange unavailable", e); }
        if (g[0] == null) fail.run();
        else main.postDelayed(fail, 4500);
    }

    // ---- Host: be found, answer guests ----

    @SuppressLint("MissingPermission")
    void advertise(String rid, int port, String name, HostInfo info) {
        if (advCb != null) return;
        if (!usable()) { Log.i(TAG, "no Bluetooth signal: " + whyNot()); return; }
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { Log.i(TAG, "this phone cannot send Bluetooth signals"); return; }
        server = app.getSystemService(BluetoothManager.class).openGattServer(app, new BluetoothGattServerCallback() {
            @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int req, BluetoothGattCharacteristic c,
                                                               boolean prepared, boolean needReply, int off, byte[] v) {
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
                byte[] all = replies.get(d.getAddress());
                if (all == null || off > all.length) { server.sendResponse(d, req, BluetoothGatt.GATT_FAILURE, off, null); return; }
                server.sendResponse(d, req, BluetoothGatt.GATT_SUCCESS, off, Arrays.copyOfRange(all, off, all.length));
            }
            @Override public void onConnectionStateChange(BluetoothDevice d, int status, int state) {
                if (state == BluetoothProfile.STATE_DISCONNECTED) { replies.remove(d.getAddress()); keys.remove(d.getAddress()); }
            }
        });
        if (server == null) return;
        BluetoothGattService s = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        s.addCharacteristic(new BluetoothGattCharacteristic(KEY_CHAR, BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE));
        s.addCharacteristic(new BluetoothGattCharacteristic(INFO_CHAR, BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ));
        s.addCharacteristic(new BluetoothGattCharacteristic(CAND_CHAR, BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE));
        server.addService(s);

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
        advCb = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings s) { Log.i(TAG, "sending Bluetooth signal"); }
            @Override public void onStartFailure(int code) { Log.w(TAG, "Bluetooth signal failed " + code); }
        };
        try { advertiser.startAdvertising(set, data, resp, advCb); } catch (Exception e) { Log.w(TAG, "advertise", e); advCb = null; }
    }

    @SuppressLint("MissingPermission")
    void stopAdvertise() {
        if (advCb != null) { try { advertiser.stopAdvertising(advCb); } catch (Exception ignored) { } advCb = null; }
        if (server != null) { try { server.close(); } catch (Exception ignored) { } server = null; }
        replies.clear();
        keys.clear();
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

    /** Host: opens a Bluetooth channel listener for guests with no Wi-Fi path. Null if not possible. */
    @SuppressLint("MissingPermission")
    BtLink.Listener listen(java.util.function.Consumer<dev.player.huddle.core.Link> onLink) {
        if (!usable()) return null;
        try { return new BtLink.Listener(adapter, onLink); }
        catch (Exception e) { Log.w(TAG, "no Bluetooth channel", e); return null; }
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
