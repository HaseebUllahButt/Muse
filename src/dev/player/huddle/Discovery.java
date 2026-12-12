package dev.player.huddle;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds sessions nearby and lets others find ours, two ways at once:
 * 1. Same Wi-Fi network (or the same phone hotspot): network service discovery.
 * 2. Wi-Fi Direct: a phone-to-phone Wi-Fi link. Normal Wi-Fi and mobile data stay on.
 */
public final class Discovery {
    static final String TYPE = "_huddle._tcp";
    private static final String TAG = "HuddleFind";
    private static final String GO_IP = "192.168.49.1";   // the Wi-Fi Direct host is always here

    /** A session found nearby. host is null if only Wi-Fi Direct can reach it. */
    public static final class Room {
        public final String rid;
        public String name, host, ssid, pass;
        int freq;                          // Wi-Fi Direct channel of the host, MHz
        java.util.List<String> udp;        // host's internet addresses for the direct link
        byte[] udpSecret;
        public int port;
        long seen;
        /** Found over Bluetooth: the host phone, and the addresses it shared in private. */
        android.bluetooth.BluetoothDevice dev;
        java.util.List<String> lan;
        int psm;
        Room(String rid) { this.rid = rid; }
        /** Short text about how this room is reached. */
        public String how() { return host != null ? "Same Wi-Fi" : dev != null ? "Nearby" : "Direct link"; }
    }

    interface Joined { void done(String ip, boolean ok); }

    private final Context app;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private final WifiP2pManager p2p;
    private WifiP2pManager.Channel ch;
    private final LinkedHashMap<String, Room> rooms = new LinkedHashMap<>();
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving, scanning, directJoined;
    private int directAttempt;
    private NsdManager.DiscoveryListener nsdFind;
    private NsdManager.RegistrationListener nsdReg;
    private WifiP2pDnsSdServiceInfo p2pService;
    private String ownRid;
    final BleLink ble;
    private volatile String groupSsid, groupPass;
    /** Direct internet link (host): our addresses, the secret, and what to do with a guest's addresses. */
    private volatile java.util.function.Supplier<java.util.List<String>> udpMine;
    private volatile byte[] udpSecret;
    private volatile java.util.function.Consumer<java.util.List<String>> udpGuest;

    void setUdp(java.util.function.Supplier<java.util.List<String>> mine, byte[] secret,
                java.util.function.Consumer<java.util.List<String>> onGuest) {
        udpMine = mine;
        udpSecret = secret;
        udpGuest = onGuest;
    }
    private volatile int groupFreq;     // our Wi-Fi Direct group, shared only in private

    private String advName;
    private int advPort;
    private java.util.function.Consumer<dev.player.huddle.core.Link> advOnBtLink;

    Discovery(Context c, Runnable changed) {
        app = c.getApplicationContext();
        this.changed = changed;
        nsd = app.getSystemService(NsdManager.class);
        p2p = app.getSystemService(WifiP2pManager.class);
        ble = new BleLink(app);
        // Bluetooth turned on or off while the screen is open: start or stop the Bluetooth part at once.
        android.content.IntentFilter f = new android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED);
        android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context x, android.content.Intent i) {
                int st = i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1);
                if (st == android.bluetooth.BluetoothAdapter.STATE_ON) main.postDelayed(Discovery.this::bluetoothCameOn, 500);
                if (st == android.bluetooth.BluetoothAdapter.STATE_ON || st == android.bluetooth.BluetoothAdapter.STATE_OFF) changed.run();
            }
        };
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else app.registerReceiver(r, f);
    }

    private void bluetoothCameOn() {
        Log.i(TAG, "Bluetooth came on");
        if (ownRid != null) {
            if (btListener == null && advOnBtLink != null) btListener = ble.listen(advOnBtLink);
            startBleAdvert();
        }
        if (scanning) startBleScan();
    }

    /** True if Bluetooth is on and allowed, so phones off this Wi-Fi can be found. */
    public boolean bluetoothOn() { return ble.usable(); }

    /** True if the phone has Bluetooth but it is switched off. */
    public boolean bluetoothOff() { return ble.off(); }

    /** True if the phone allows Wi-Fi Direct (needs a permission on this Android version). */
    public boolean directAllowed() {
        if (p2p == null) return false;
        String perm = Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES"
                : Manifest.permission.ACCESS_FINE_LOCATION;
        return app.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    /** The permission needed for Wi-Fi Direct. */
    public static String directPermission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES" : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    private WifiP2pManager.Channel channel() {
        if (ch == null && p2p != null) ch = p2p.initialize(app, Looper.getMainLooper(), () -> ch = null);
        return ch;
    }

    /** Rooms found, newest last. Rooms not seen for 30 s drop out. */
    public List<Room> rooms() {
        long now = System.currentTimeMillis();
        ArrayList<Room> out = new ArrayList<>();
        for (Room r : rooms.values()) if (now - r.seen < 30_000 && !r.rid.equals(ownRid)) out.add(r);
        return out;
    }

    public boolean isScanning() { return scanning; }

    // ---- Looking for rooms ----

    public void startScan() {
        if (scanning) return;
        scanning = true;
        nsdFind = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int e) { Log.w(TAG, "nsd find failed " + e); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onServiceFound(NsdServiceInfo s) { main.post(() -> resolve(s)); }
            @Override public void onServiceLost(NsdServiceInfo s) { }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, nsdFind); }
        catch (Exception e) { Log.w(TAG, "nsd", e); nsdFind = null; }
        startDirectScan();
        startBleScan();
        main.post(rescan);
    }

    private void startBleScan() {
        ble.startScan((rid, name, port, dev) -> {
            if (rid.equals(ownRid)) return;
            Room r = room(rid);
            if (r.dev == null) Log.i(TAG, "found " + name + " over Bluetooth");
            if (r.name == null) r.name = name;
            if (r.port == 0) r.port = port;
            r.dev = dev;
            changed.run();
        });
    }

    public void stopScan() {
        if (!scanning) return;
        scanning = false;
        main.removeCallbacks(rescan);
        ble.stopScan();
        if (nsdFind != null) { try { nsd.stopServiceDiscovery(nsdFind); } catch (Exception ignored) { } nsdFind = null; }
        if (channel() != null && directAllowed()) {
            try { p2p.clearServiceRequests(ch, null); p2p.stopPeerDiscovery(ch, null); } catch (Exception ignored) { }
        }
    }

    /** Asks again every 8 s; Wi-Fi Direct search stops by itself after a while. */
    private final Runnable rescan = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            discoverDirect();
            changed.run();
            main.postDelayed(this, 8000);
        }
    };

    private void resolve(NsdServiceInfo s) {
        toResolve.add(s);
        if (!resolving) resolveNext();
    }

    private void resolveNext() {
        NsdServiceInfo s = toResolve.poll();
        if (s == null) { resolving = false; return; }
        resolving = true;
        try {
            nsd.resolveService(s, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo si, int e) { main.post(Discovery.this::resolveNext); }
                @Override public void onServiceResolved(NsdServiceInfo si) {
                    main.post(() -> {
                        Map<String, byte[]> a = si.getAttributes();
                        String rid = text(a.get("rid"));
                        // Android caches Direct advertisements after leaving a group.
                        // A Direct address alone is not a reachable shared Wi-Fi room.
                        String ip = si.getHost() == null ? null : si.getHost().getHostAddress();
                        if (!rid.isEmpty() && ip != null && !GO_IP.equals(ip)) {
                            Room r = room(rid);
                            r.name = text(a.get("n")).isEmpty() ? si.getServiceName() : text(a.get("n"));
                            r.host = ip;
                            r.port = si.getPort();
                            changed.run();
                        }
                        resolveNext();
                    });
                }
            });
        } catch (Exception e) { main.post(this::resolveNext); }
    }

    @SuppressLint("MissingPermission")
    private void startDirectScan() {
        if (channel() == null || !directAllowed()) return;
        p2p.setDnsSdResponseListeners(ch, (name, type, dev) -> { },
                (domain, txt, dev) -> {
                    String rid = txt.get("rid");
                    if (rid == null || !domain.contains("_huddle")) return;
                    Room r = room(rid);
                    if (r.name == null) Log.i(TAG, "found " + txt.get("n") + " over Wi-Fi Direct");
                    if (r.name == null) r.name = txt.get("n");
                    try { r.port = r.host == null ? Integer.parseInt(txt.get("p")) : r.port; } catch (Exception ignored) { }
                    changed.run();
                });
        p2p.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(TYPE), null);
    }

    @SuppressLint("MissingPermission")
    private void discoverDirect() {
        if (channel() == null || !directAllowed()) return;
        try {
            p2p.discoverPeers(ch, null);                 // some phones answer room searches only while searching for phones
            p2p.discoverServices(ch, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { }
                @Override public void onFailure(int r) { Log.w(TAG, "direct search failed " + r); }
            });
        } catch (Exception e) { Log.w(TAG, "p2p find", e); }
    }

    private Room room(String rid) {
        Room r = rooms.get(rid);
        if (r == null) { r = new Room(rid); rooms.put(rid, r); }
        r.seen = System.currentTimeMillis();
        return r;
    }

    // ---- Being found (host) ----

    @SuppressLint("MissingPermission")
    private BtLink.Listener btListener;

    void advertise(String name, String rid, int port, java.util.function.Consumer<dev.player.huddle.core.Link> onBtLink) {
        btListener = ble.listen(onBtLink);
        ownRid = rid;
        advName = name;
        advPort = port;
        advOnBtLink = onBtLink;
        NsdServiceInfo si = new NsdServiceInfo();
        si.setServiceName(name);
        si.setServiceType(TYPE);
        si.setPort(port);
        si.setAttribute("rid", rid);
        si.setAttribute("n", name);
        nsdReg = new NsdManager.RegistrationListener() {
            @Override public void onRegistrationFailed(NsdServiceInfo s, int e) { Log.w(TAG, "nsd reg failed " + e); }
            @Override public void onUnregistrationFailed(NsdServiceInfo s, int e) { }
            @Override public void onServiceRegistered(NsdServiceInfo s) { Log.i(TAG, "on Wi-Fi as " + s.getServiceName()); }
            @Override public void onServiceUnregistered(NsdServiceInfo s) { }
        };
        try { nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, nsdReg); } catch (Exception e) { Log.w(TAG, "nsd reg", e); }
        startBleAdvert();
        startDirectGroup(name, rid, port);
    }

    private void startBleAdvert() {
        String rid = ownRid, name = advName;
        int port = advPort;
        if (rid == null) return;
        try {                                          // Bluetooth is extra: a failure must not stop the Huddle
            ble.advertise(rid, port, name, new BleLink.HostInfo() {
                @Override public BleLink.Info now() {
                    BleLink.Info i = new BleLink.Info();
                    i.lan = BleLink.localAddresses();
                    i.port = port;
                    i.ssid = groupSsid;
                    i.pass = groupPass;
                    i.freq = groupFreq;
                    if (i.pass != null) main.post(() -> refreshGroup(rid, i));
                    i.psm = btListener == null ? 0 : btListener.psm;
                    java.util.function.Supplier<java.util.List<String>> u = udpMine;
                    if (u != null && udpSecret != null) { i.udp = u.get(); i.udpSecret = udpSecret; }
                    return i;
                }
                @Override public void guestUdp(java.util.List<String> a) {
                    java.util.function.Consumer<java.util.List<String>> g = udpGuest;
                    if (g != null) g.accept(a);
                }
            });
        } catch (RuntimeException e) { Log.w(TAG, "no Bluetooth signal", e); }
    }

    // Some phones drop an empty group after ten seconds. Reopen it on the channel
    // sent to this guest, without disturbing a group that still has listeners.
    @SuppressLint("MissingPermission")
    private void refreshGroup(String rid, BleLink.Info info) {
        if (!rid.equals(ownRid) || ch == null || !directAllowed()) return;
        p2p.requestGroupInfo(ch, group -> {
            if (group != null || !rid.equals(ownRid) || groupSsid == null) return;
            WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(info.ssid)
                    .setPassphrase(info.pass).enablePersistentMode(false);
            if (info.freq > 0) b.setGroupOperatingFrequency(info.freq);
            p2p.createGroup(ch, b.build(), new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { Log.i(TAG, "reopened direct group"); }
                @Override public void onFailure(int reason) { Log.w(TAG, "reopen failed " + reason); }
            });
        });
    }

    private void startDirectGroup(String name, String rid, int port) {
        if (channel() == null || !directAllowed()) return;
        String ssid = "DIRECT-hd-" + randomText(4);
        String pass = randomText(12);
        // Keep both Wi-Fi connections on the same channel when possible. Switching
        // bands for every burst makes transfers slow and the clock measurements noisy.
        int freq = 0;
        try {
            android.net.wifi.WifiManager wifi = app.getSystemService(android.net.wifi.WifiManager.class);
            if (wifi != null) freq = wifi.getConnectionInfo().getFrequency();
        } catch (RuntimeException ignored) { }
        boolean shared = (freq >= 2412 && freq <= 2472) || (freq >= 5180 && freq <= 5240)
                || (freq >= 5745 && freq <= 5825);
        WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass)
                .enablePersistentMode(false);
        WifiP2pConfig cfg = (shared ? b.setGroupOperatingFrequency(freq)
                : b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)).build();
        WifiP2pConfig any = new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass)
                .enablePersistentMode(false).setGroupOperatingBand(shared ? WifiP2pConfig.GROUP_OWNER_BAND_2GHZ
                        : WifiP2pConfig.GROUP_OWNER_BAND_AUTO).build();
        p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {     // drop a stale group first
            @Override public void onSuccess() { createGroup(cfg, any, name, rid, port, ssid, pass); }
            @Override public void onFailure(int r) { createGroup(cfg, any, name, rid, port, ssid, pass); }
        });
    }

    @SuppressLint("MissingPermission")
    private void createGroup(WifiP2pConfig cfg, WifiP2pConfig fallback, String name, String rid, int port, String ssid, String pass) {
        p2p.createGroup(ch, cfg, new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                groupSsid = ssid;
                groupPass = pass;
                main.postDelayed(() -> p2p.requestGroupInfo(ch, g -> {
                    groupFreq = g == null ? 0 : g.getFrequency();
                    Log.i(TAG, "direct group " + ssid + " on " + groupFreq + " MHz");
                }), 1000);
                HashMap<String, String> txt = new HashMap<>();
                txt.put("rid", rid);
                txt.put("n", name);
                txt.put("p", String.valueOf(port));
                p2pService = WifiP2pDnsSdServiceInfo.newInstance(rid, TYPE, txt);
                p2p.addLocalService(ch, p2pService, null);
                main.post(stayVisible);
            }
            @Override public void onFailure(int r) {
                Log.w(TAG, "direct group failed " + r + (fallback != null ? ", trying any band" : ""));
                if (fallback != null) createGroup(fallback, null, name, rid, port, ssid, pass);
            }
        });
    }

    /** The host must search now and then, or other phones cannot see its Wi-Fi Direct room. */
    private final Runnable stayVisible = new Runnable() {
        @SuppressLint("MissingPermission")
        @Override public void run() {
            if (p2pService == null || ch == null) return;
            try { p2p.discoverPeers(ch, null); } catch (Exception ignored) { }
            main.postDelayed(this, 30_000);
        }
    };

    // Some chips cannot broadcast a hotspot while an empty Direct group is
    // reserving the radio. Never remove a group that has connected listeners.
    @SuppressLint("MissingPermission")
    void prepareHotspot(Runnable ready) {
        if (ch == null || groupSsid == null || !directAllowed()) { ready.run(); return; }
        String rid = ownRid;
        p2p.requestGroupInfo(ch, group -> {
            if (rid == null || !rid.equals(ownRid)) return;
            if (group == null || !group.isGroupOwner() || !group.getNetworkName().equals(groupSsid)
                    || !group.getClientList().isEmpty()) { ready.run(); return; }
            main.removeCallbacks(stayVisible);
            if (p2pService != null) p2p.removeLocalService(ch, p2pService, null);
            p2pService = null;
            groupSsid = groupPass = null;
            groupFreq = 0;
            p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { main.postDelayed(ready, 450); }
                @Override public void onFailure(int reason) { ready.run(); }
            });
        });
    }

    void stopAdvertise() {
        ownRid = null;
        advOnBtLink = null;
        groupSsid = groupPass = null;
        groupFreq = 0;
        ble.stopAdvertise();
        if (btListener != null) { btListener.close(); btListener = null; }
        main.removeCallbacks(stayVisible);
        if (nsdReg != null) { try { nsd.unregisterService(nsdReg); } catch (Exception ignored) { } nsdReg = null; }
        if (ch != null && p2pService != null) {
            p2p.removeLocalService(ch, p2pService, null);
            p2p.removeGroup(ch, null);
            p2pService = null;
        }
    }

    // ---- Joining (guest) ----

    /** Gets the host's addresses and Wi-Fi Direct password over Bluetooth, if it was found that way. */
    void prepare(Room r, Runnable done) { prepare(r, null, done); }

    void prepare(Room r, BleLink.Mine mine, Runnable done) {
        if (r.lan != null) { done.run(); return; }
        if (r.dev == null) {
            if (!ble.usable()) { done.run(); return; }
            // Found over Wi-Fi only, and that link failed: look for the same room over Bluetooth for a few seconds.
            boolean[] over = { false };
            Runnable finish = () -> {
                if (over[0]) return;
                over[0] = true;
                if (!scanning) ble.stopScan();
                if (r.dev != null) prepare(r, mine, done); else done.run();
            };
            ble.startScan((rid, name, port, dev) -> { if (rid.equals(r.rid)) { r.dev = dev; finish.run(); } });
            main.postDelayed(finish, 8000);
            return;
        }
        ble.fetch(r.dev, mine, info -> {
            if (info != null) {
                r.lan = info.lan;
                if (info.port > 0) r.port = info.port;
                r.ssid = info.ssid;
                r.freq = info.freq;
                r.udp = info.udp;
                r.udpSecret = info.udpSecret;
                r.pass = info.pass;
                r.psm = info.psm;
            }
            done.run();
        });
    }

    @SuppressLint("MissingPermission")
    void connectDirect(Room r, Joined cb) {
        if (channel() == null || !directAllowed() || r.ssid == null || r.pass == null) { cb.done(null, false); return; }
        int attempt = ++directAttempt;
        // Android can retain a group across an app restart. Joining it again
        // fails on some phones even though the original link is still usable.
        p2p.requestGroupInfo(ch, group -> {
            if (attempt != directAttempt) return;
            if (group != null && !group.isGroupOwner() && r.ssid.equals(group.getNetworkName())) {
                Log.i(TAG, "reusing current direct group");
                directJoined = true;
                waitForLink(cb, 0, attempt);
            } else if (group == null) {
                joinGroup(r, cb, attempt, true);
            } else if (group.getNetworkName() != null && group.getNetworkName().startsWith("DIRECT-hd-")
                    && (!group.isGroupOwner() || group.getClientList().isEmpty())) {
                Log.i(TAG, "replacing idle Huddle group");
                p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                    @Override public void onSuccess() {
                        main.postDelayed(() -> joinGroup(r, cb, attempt, true), 400);
                    }
                    @Override public void onFailure(int reason) {
                        if (attempt == directAttempt) cb.done(null, false);
                    }
                });
            } else {
                // A different group may belong to another app.
                cb.done(null, false);
            }
        });
    }

    @SuppressLint("MissingPermission")
    private void joinGroup(Room r, Joined cb, int attempt, boolean first) {
        if (attempt != directAttempt) return;
        if (ch == null || !directAllowed()) { cb.done(null, false); return; }
        WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(r.ssid).setPassphrase(r.pass);
        if (first && r.freq > 0) b.setGroupOperatingFrequency(r.freq);
        Log.i(TAG, "joining direct group " + (first ? "on " + r.freq + " MHz" : "on any channel"));
        directJoined = true;
        p2p.connect(ch, b.build(), new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { if (attempt == directAttempt) waitForLink(cb, 0, attempt); }
            @Override public void onFailure(int reason) {
                if (attempt != directAttempt) return;
                directJoined = false;
                Log.w(TAG, "direct connect failed " + reason);
                if (first) main.postDelayed(() -> joinGroup(r, cb, attempt, false), 450);
                else cb.done(null, false);
            }
        });
    }

    private void waitForLink(Joined cb, int tries, int attempt) {
        if (attempt != directAttempt) return;
        if (ch == null) { cb.done(null, false); return; }
        p2p.requestConnectionInfo(ch, info -> {
            if (attempt != directAttempt) return;
            if (info != null && info.groupFormed && info.groupOwnerAddress != null) {
                cb.done(info.groupOwnerAddress.getHostAddress(), true);
            } else if (tries < 16) {
                main.postDelayed(() -> waitForLink(cb, tries + 1, attempt), 500);
            } else {
                Log.w(TAG, "direct link did not form in 8 s");
                disconnectDirect();
                cb.done(GO_IP, false);
            }
        });
    }

    void disconnectDirect() {
        directAttempt++;
        if (!directJoined || ch == null) return;
        directJoined = false;
        p2p.cancelConnect(ch, null);
        p2p.removeGroup(ch, null);
    }

    private static String text(byte[] b) { return b == null ? "" : new String(b, StandardCharsets.UTF_8); }

    private static String randomText(int n) {
        String abc = "abcdefghjkmnpqrstuvwxyz23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) b.append(abc.charAt(r.nextInt(abc.length())));
        return b.toString();
    }
}
