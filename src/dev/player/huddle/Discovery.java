package dev.player.huddle;

import dev.player.huddle.core.Diag;
import dev.player.huddle.core.DirectChannel;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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

import dev.player.huddle.core.Server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Finds sessions nearby and lets others find ours, two ways at once:
 * 1. Same Wi-Fi network (or the same phone hotspot): network service discovery.
 * 2. Wi-Fi Direct: a phone-to-phone Wi-Fi link. Normal Wi-Fi and mobile data stay on.
 */
public final class Discovery {
    static final String TYPE = "_huddle._tcp";
    private static final String TAG = "HuddleFind";
    static final int DIRECT_MS = 9000;
    // Allow time for a second connection request if the first packet is lost.
    static final int LAN_CONNECT_MS = 1500;
    private String joinedSsid, joinedOwner;
    private boolean reverseClient;

    /** A session found nearby. host is null if only Wi-Fi Direct can reach it. */
    public static final class Room {
        public final String rid;
        public String name, host, ssid, pass;
        int freq;                          // Wi-Fi Direct channel of the host, MHz
        java.util.List<String> udp;        // host's internet addresses for the direct link
        byte[] udpSecret;
        public int port;
        long seen; // Bluetooth and Direct sightings only
        boolean visible;
        long wifiSeen;
        boolean retryAddress() { return host != null && wifi == null; }
        private WifiListing wifi;
        /** Found over Bluetooth: the host phone, and the addresses it shared in private. */
        android.bluetooth.BluetoothDevice dev;
        java.util.List<String> lan;
        int psm;
        Room(String rid) { this.rid = rid; }
        /** True if this phone reaches the room through the Wi-Fi network both phones use. */
        boolean sameWifi() { return host != null && !host.startsWith("192.168.49."); }
        /** Short text about how this room is reached. */
        public String how() {
            return host != null ? (host.startsWith("192.168.49.") ? "Direct link" : "Same Wi-Fi") : dev != null ? "Nearby" : "Direct link";
        }
    }

    interface DirectDetails { void update(String ssid, String pass, int frequency); }
    private DirectDetails directDetails;
    private boolean recovering;

    interface Joined { void done(String ip, boolean ok); }

    private final Context app;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private final WifiP2pManager p2p;
    private WifiP2pManager.Channel ch;
    private final LinkedHashMap<String, Room> rooms = new LinkedHashMap<>();
    // Android may report a previous session long after the host left this network.
    private static final class WifiListing {
        final NsdServiceInfo service;
        NsdServiceInfo resolved;
        String rid;
        boolean checking;
        WifiListing(NsdServiceInfo service) { this.service = service; }
    }
    private final Map<String, WifiListing> wifiListings = new HashMap<>();
    private final ArrayDeque<WifiListing> toResolve = new ArrayDeque<>();
    private final ExecutorService checks = Executors.newFixedThreadPool(2);
    private boolean resolving, scanning, directJoined, scanRetried;
    private Runnable pendingSearch;
    private boolean retryNearby;

    void keepNearby() { retryNearby = true; }
    private int directAttempt;
    private NsdManager.DiscoveryListener nsdFind;
    private NsdManager.RegistrationListener nsdReg;
    private WifiP2pDnsSdServiceInfo p2pService;
    private String ownRid;
    private boolean hidden;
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

    private final java.util.function.BooleanSupplier hotspotBusy;

    Discovery(Context c, Runnable changed, java.util.function.BooleanSupplier hotspotBusy) {
        this.hotspotBusy = hotspotBusy;
        app = c.getApplicationContext();
        this.changed = changed;
        nsd = app.getSystemService(NsdManager.class);
        p2p = app.getSystemService(WifiP2pManager.class);
        ble = new BleLink(app);
        ble.onHealth(changed);
        // Bluetooth turned on or off while the screen is open: start or stop the Bluetooth part at once.
        android.content.IntentFilter f = new android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION);
        if (Build.VERSION.SDK_INT < 33) f.addAction(LocationManager.MODE_CHANGED_ACTION);
        android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context x, android.content.Intent i) {
                if (LocationManager.MODE_CHANGED_ACTION.equals(i.getAction())) {
                    if (locationOff()) {
                        groupAttempt++;
                        startingGroup = false;
                    } else if (scanning && !recovering && wifiOn()) {
                        startDirectScan();
                    }
                    changed.run();
                    return;
                }
                if (android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION.equals(i.getAction())) {
                    int state = i.getIntExtra(android.net.wifi.WifiManager.EXTRA_WIFI_STATE, -1);
                    if (state != android.net.wifi.WifiManager.WIFI_STATE_DISABLED
                            && state != android.net.wifi.WifiManager.WIFI_STATE_ENABLED) return;
                    if (scanning) scanWifi();
                    if (ownRid != null && !wifiOn()) {
                        groupAttempt++;
                        startingGroup = false;
                        main.removeCallbacks(stayVisible);
                        idleCheck++;
                        paused = false;
                        groupSsid = groupPass = null;
                        groupFreq = 0;
                        p2pService = null;
                        directDetails.update(null, null, 0);
                        advertiseWifi();
                    }
                    main.postDelayed(() -> {
                        if (ownRid != null) advertiseWifi();
                        if (ownRid != null && wifiOn()) {
                            if (groupPass == null) startDirectGroup(ownRid, false);
                            else refreshDirect();
                        }
                        changed.run();
                    }, 900);
                    return;
                }
                int st = i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1);
                if (st == android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF || st == android.bluetooth.BluetoothAdapter.STATE_OFF) {
                    // Android drops scans, signals and channels without telling the app. Start them again on STATE_ON.
                    ble.wentOff();
                    closeListener();
                }
                if (st == android.bluetooth.BluetoothAdapter.STATE_ON) {
                    ble.cameOn();
                    main.postDelayed(Discovery.this::bluetoothCameOn, 500);
                }
                if (st == android.bluetooth.BluetoothAdapter.STATE_ON || st == android.bluetooth.BluetoothAdapter.STATE_OFF) changed.run();
            }
        };
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else app.registerReceiver(r, f);
    }

    private void bluetoothCameOn() {
        Log.i(TAG, "Bluetooth came on");
        if (ownRid != null) {
            openListener();
            startBleAdvert();
        }
        if (scanning) startBleScan();
    }

    /** True if Bluetooth is on and allowed, so phones off this Wi-Fi can be found. */
    public boolean bluetoothOn() { return ble.usable(); }

    /** True if the phone has Bluetooth but it is switched off. */
    public boolean bluetoothOff() { return ble.off(); }

    /** Switches Bluetooth on without a prompt where Android allows it. */
    public boolean turnOnBluetooth() { return ble.turnOn(); }

    /** True if Bluetooth is on but the phone's Bluetooth service does not answer. Off and on again fixes it. */
    public boolean bluetoothStuck() { return ble.usable() && ble.stuck(); }

    boolean locationOff() {
        if (Build.VERSION.SDK_INT >= 33) return false;
        return !dev.player.Compat.locationEnabled(app);
    }

    boolean nearbyAllowed() {
        return app.checkSelfPermission(directPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    public boolean directAllowed() {
        return Build.VERSION.SDK_INT >= 29 && p2p != null && nearbyAllowed() && !locationOff();
    }

    boolean online() {
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (RuntimeException ignored) { return false; }
    }

    boolean wifiOn() {
        android.net.wifi.WifiManager wifi = app.getSystemService(android.net.wifi.WifiManager.class);
        return wifi != null && wifi.isWifiEnabled();
    }

    /** The permission needed for Wi-Fi Direct. */
    public static String directPermission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES" : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    static String[] directPermissions() {
        // Android 12 needs both choices in the same request, even for a precision upgrade.
        if (Build.VERSION.SDK_INT == 31 || Build.VERSION.SDK_INT == 32)
            return new String[] { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION };
        return new String[] { directPermission() };
    }

    private WifiP2pManager.Channel channel() {
        if (ch == null && p2p != null) ch = p2p.initialize(app, Looper.getMainLooper(), () -> {
            ch = null;
            p2pService = null;
            main.removeCallbacks(stayVisible);
        });
        return ch;
    }

    /** Direct scans are infrequent. Bluetooth beacons arrive several times per second. */
    public List<Room> rooms() {
        long now = System.currentTimeMillis();
        ArrayList<Room> out = new ArrayList<>();
        for (Room r : rooms.values()) {
            boolean visible = (r.host != null || now - r.seen < (r.dev == null ? 20_000 : 5500)
                    || r.dev != null && ble.linkedTo(r.dev)) && !r.rid.equals(ownRid);
            if (r.visible != visible) Diag.log("discovery", visible ? "in range " + r.how() : "lost nearby Huddle");
            r.visible = visible;
            if (visible) out.add(r);
        }
        return out;
    }

    public boolean isScanning() { return scanning; }

    // ---- Looking for rooms ----

    void restoreTarget(Room target) {
        stopScan();
        rooms.put(target.rid, target);
    }

    public void startScan() { startScan(false); }

    void startScan(boolean recovery) {
        if (scanning) return;
        if (pendingSearch != null) {
            main.removeCallbacks(pendingSearch);
            pendingSearch = null;
            ble.stopScan();
        }
        scanning = true;
        scanRetried = false;
        recovering = recovery;
        boolean retry = retryNearby && !recovering;
        retryNearby = false;
        if (retry) {
            // Copy sightings only. Late private replies still belong to the old tap.
            long now = System.currentTimeMillis();
            rooms.replaceAll((id, old) -> {
                Room r = new Room(id);
                r.name = old.name;
                r.port = old.port;
                r.seen = old.seen;
                r.dev = old.dev;
                r.wifiSeen = old.wifiSeen;
                if (now - old.wifiSeen < 20_000) r.host = old.host;
                return r;
            });
            rooms.values().removeIf(r -> r.host == null && now - r.seen >= (r.dev == null ? 20_000 : 5500));
        } else if (!recovering) rooms.clear();
        startBleScan();
        scanWifi(retry);
        // Searching for other Direct groups interferes with joining the one we already know.
        if (!recovering && wifiOn()) startDirectScan();
        main.post(rescan);
    }

    void scanWifi() { scanWifi(false); }

    private void scanWifi(boolean retry) {
        if (!scanning) return;
        stopWifiScan();
        if (!recovering) for (Room r : rooms.values()) {
            r.wifi = null;
            if (!retry || !wifiOn()) r.host = null;
            else if (r.host != null) {
                String ip = r.host;
                int port = r.port;
                checks.execute(() -> {
                    boolean ok = verifiedLocal(ip, port, r.rid);
                    main.post(() -> {
                        if (!scanning || rooms.get(r.rid) != r || !r.retryAddress()) return;
                        if (!ok) { r.host = null; changed.run(); }
                    });
                });
                // Only a new Wi-Fi listing can keep this address beyond the sighting window.
                main.postDelayed(() -> {
                    if (scanning && rooms.get(r.rid) == r && r.retryAddress()) {
                        r.host = null;
                        changed.run();
                    }
                }, Math.max(0, r.wifiSeen + 20_000 - System.currentTimeMillis()));
            }
        }
        if (!wifiOn()) { changed.run(); return; }
        nsdFind = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int e) { Diag.log("discovery", "Wi-Fi search failed " + e); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onServiceFound(NsdServiceInfo s) { main.post(() -> { if (this == nsdFind) resolve(s); }); }
            @Override public void onServiceLost(NsdServiceInfo s) {
                main.post(() -> {
                    if (this == nsdFind) withdraw(wifiListings.remove(s.getServiceName()));
                });
            }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, nsdFind); }
        catch (Exception e) { Log.w(TAG, "nsd", e); nsdFind = null; }
    }

    private void stopWifiScan() {
        toResolve.clear();
        wifiListings.clear();
        if (nsdFind != null) {
            try { nsd.stopServiceDiscovery(nsdFind); } catch (Exception ignored) { }
            nsdFind = null;
        }
    }

    private void startBleScan() {
        ble.startScan(!recovering, (rid, name, port, dev) -> {
            if (!scanning || rid.equals(ownRid)) return;
            Room r = room(rid);
            if (dev.equals(r.dev)) return; // room() already refreshed its last sighting
            if (!recovering) rooms.values().removeIf(old -> old != r && dev.equals(old.dev) && old.host == null);
            if (r.dev == null) {
                Diag.log("discovery", "found over Bluetooth");
                if (!recovering) ble.prepare(dev, rid, port);
            }
            if (r.name == null) r.name = name;
            if (r.port == 0) r.port = port;
            r.dev = dev;
            changed.run();
        });
    }

    public void stopScan() {
        if (!scanning) return;
        scanning = false;
        ble.cancelPreparation();
        main.removeCallbacks(rescan);
        ble.stopScan();
        stopWifiScan();
        if (recovering) { recovering = false; return; }
        if (channel() != null && directAllowed()) {
            try { p2p.clearServiceRequests(ch, null); p2p.stopPeerDiscovery(ch, null); } catch (Exception ignored) { }
        }
    }

    /** Asks again every 8 s; Wi-Fi Direct search stops by itself after a while. */
    private final Runnable rescan = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            startBleScan(); // retry a failed scan after Bluetooth comes back or Android lifts a scan limit
            // Android's peer search shares the radio with Bluetooth and can delay
            // opening the private channel. Bluetooth already carries Direct details.
            if (!recovering && (!ble.working() || scanRetried && rooms().isEmpty())) discoverDirect();
            scanRetried = true;
            for (WifiListing listing : wifiListings.values()) verify(listing);
            changed.run();
            main.postDelayed(this, 8000);
        }
    };

    private void resolve(NsdServiceInfo s) {
        WifiListing listing = new WifiListing(s);
        withdraw(wifiListings.put(s.getServiceName(), listing));
        toResolve.add(listing);
        if (!resolving) resolveNext();
    }

    private void resolveNext() {
        WifiListing listing = toResolve.poll();
        if (listing == null) { resolving = false; return; }
        resolving = true;
        try {
            nsd.resolveService(listing.service, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo si, int e) { main.post(Discovery.this::resolveNext); }
                @Override public void onServiceResolved(NsdServiceInfo si) {
                    main.post(() -> {
                        listing.rid = text(si.getAttributes().get("rid"));
                        listing.resolved = si;
                        verify(listing);
                        resolveNext();
                    });
                }
            });
        } catch (Exception e) { main.post(this::resolveNext); }
    }

    private void withdraw(WifiListing listing) {
        if (listing == null || recovering) return;
        Room r = rooms.get(listing.rid);
        if (r != null && r.wifi == listing) {
            Diag.log("discovery", "lost shared Wi-Fi");
            r.wifi = null;
            r.host = null;
            changed.run();
        }
    }

    private void verify(WifiListing listing) {
        NsdServiceInfo si = listing.resolved;
        String service = listing.service.getServiceName();
        if (si == null || listing.checking || listing != wifiListings.get(service)
                || listing.rid.isEmpty() || listing.rid.equals(ownRid) || si.getHost() == null) return;
        listing.checking = true;
        checks.execute(() -> {
            boolean confirmed = reachable(si.getHost(), si.getPort(), listing.rid);
            main.post(() -> {
                listing.checking = false;
                if (listing != wifiListings.get(service)) return; // lost, superseded or no longer scanning
                if (!confirmed) { withdraw(listing); return; }
                Room r = rooms.computeIfAbsent(listing.rid, Room::new);
                String name = text(si.getAttributes().get("n"));
                r.name = name.isEmpty() ? si.getServiceName() : name;
                if (r.host == null) Diag.log("discovery", "verified shared Wi-Fi");
                r.wifi = listing;
                r.wifiSeen = System.currentTimeMillis();
                r.host = si.getHost().getHostAddress();
                r.port = si.getPort();
                changed.run();
            });
        });
    }

    // Never use a mobile route to confirm a cached local service.
    boolean verifiedLocal(String ip, int port, String rid) {
        InetAddress address = Net.numeric(ip);
        return address != null && reachable(address, port, rid);
    }

    private boolean reachable(InetAddress address, int port, String rid) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isMulticastAddress()
                || port <= 0 || port > 65535) return false;
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        boolean tried = false;
        try {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                var link = cm.getLinkProperties(network);
                if (link == null || link.getLinkAddresses().stream().noneMatch(local ->
                        !address.equals(local.getAddress())
                        && Net.samePrefix(local.getAddress(), address, local.getPrefixLength()))) continue;
                tried = true;
                try (Socket socket = network.getSocketFactory().createSocket()) {
                    socket.connect(new InetSocketAddress(address, port), LAN_CONNECT_MS);
                    socket.setSoTimeout(1200);
                    if (Server.probe(socket, rid)) return true;
                } catch (IOException ignored) { }
            }
        } catch (RuntimeException ignored) { } // Android removed the network.
        // Wi-Fi Direct and a hotspot on this phone are local links, not Android networks.
        // Android routes them without a network, and the Huddle ID check still applies.
        if (tried || !onLocalLink(address)) return false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), LAN_CONNECT_MS);
            socket.setSoTimeout(1200);
            return Server.probe(socket, rid);
        } catch (IOException | RuntimeException e) { return false; }
    }

    static boolean onLocalLink(String ip) {
        return onLocalLink(Net.numeric(ip));
    }

    /** True if address is on a link of this phone that is not mobile data or VPN, and is not this phone. */
    private static boolean onLocalLink(InetAddress address) {
        if (!(address instanceof java.net.Inet4Address)) return false;
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || n.startsWith("rmnet") || n.startsWith("ccmni")
                        || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress local = ia.getAddress();
                    if (local instanceof java.net.Inet4Address && !local.equals(address)
                            && Net.samePrefix(local, address, ia.getNetworkPrefixLength())) return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    @SuppressLint("MissingPermission")
    private void startDirectScan() {
        if (channel() == null || !directAllowed()) return;
        p2p.setDnsSdResponseListeners(ch, (name, type, dev) -> { },
                (domain, txt, dev) -> {
                    String rid = txt.get("rid");
                    if (!scanning || recovering || rid == null || !domain.contains("_huddle")) return;
                    Room r = room(rid);
                    if (r.name == null) Diag.log("discovery", "found over Wi-Fi Direct");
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
                @Override public void onFailure(int r) { Diag.log("direct", "search failed " + r); }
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

    private int listenAttempt;
    private java.util.function.IntConsumer btPortChanged;

    int bluetoothPort() { return btListener == null ? 0 : btListener.psm; }

    /** The host gets the Bluetooth channel number when the channel opens, and again after a Bluetooth restart. */
    void onBluetoothPort(java.util.function.IntConsumer c) { btPortChanged = c; }

    private void openListener() {
        if (Build.VERSION.SDK_INT < 29 || btListener != null || advOnBtLink == null) return;
        int attempt = ++listenAttempt;
        ble.listen(advOnBtLink, l -> {
            if (attempt != listenAttempt || ownRid == null || btListener != null) { if (l != null) l.close(); return; }
            btListener = l;
            java.util.function.IntConsumer c = btPortChanged;
            if (l != null && c != null) c.accept(l.psm);
        });
    }

    private void closeListener() {
        listenAttempt++;
        if (btListener != null) { btListener.close(); btListener = null; }
    }

    void advertise(String name, String rid, int port, boolean hide, DirectDetails details, java.util.function.Consumer<dev.player.huddle.core.Link> onBtLink) {
        directDetails = details;
        hidden = hide;
        ownRid = rid;
        advName = name;
        advPort = port;
        advOnBtLink = onBtLink;
        openListener();
        advertiseWifi();
        startBleAdvert();
        startDirectGroup(rid, true);
    }

    // Stop publishing the room without tearing down links that listeners already use.
    void setHidden(boolean hide) {
        hidden = hide;
        if (hide) {
            main.removeCallbacks(stayVisible);
            ble.stopAdvertise();
            if (nsdReg != null) {
                try { nsd.unregisterService(nsdReg); } catch (Exception ignored) { }
                nsdReg = null;
            }
            if (ch != null && p2pService != null) {
                p2p.removeLocalService(ch, p2pService, null);
                p2pService = null;
            }
        } else {
            advertiseWifi();
            startBleAdvert();
            advertiseDirect();
        }
    }

    void advertiseWifi() {
        if (ownRid == null || hidden) return;
        if (nsdReg != null) {
            try { nsd.unregisterService(nsdReg); } catch (Exception ignored) { }
            nsdReg = null;
        }
        if (!wifiOn()) return;
        String name = advName, rid = ownRid;
        int port = advPort;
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
        refreshDirect();
    }

    private HostCore directHost;
    private boolean paused;
    private int idleCheck;
    private long resumeAfter;

    private List<Link> listeners;

    private boolean sharedOnly() {
        try {
            var wifi = app.getSystemService(android.net.wifi.WifiManager.class);
            return DirectChannel.sharedOnly(DirectChannel.listeners(directHost), wifi.getConnectionInfo().getIpAddress());
        } catch (RuntimeException ignored) { return false; }
    }

    void membersChanged(HostCore session) {
        List<Link> links = DirectChannel.listeners(session);
        if (session == directHost && links.equals(listeners)) return;
        directHost = session;
        listeners = links;
        if (paused && !sharedOnly()) needDirect("membership changed");
        else checkIdleLater();
    }

    // Leave time for a guest that already fetched the password to finish joining.
    private void checkIdleLater() {
        int check = ++idleCheck;
        if (paused || groupPass == null || reverseClient || startingGroup) return;
        int wifi = wifiFrequency();
        if (!DirectChannel.different(wifi, groupFreq)) {
            Diag.log("direct", "keep group, same or unknown channel Wi-Fi=" + wifi + " Direct=" + groupFreq);
            return;
        }
        if (!sharedOnly()) {
            Diag.log("direct", "keep group, cannot confirm all listeners use shared Wi-Fi");
            return;
        }
        Diag.log("direct", "different channels, check for idle group after join window");
        main.postDelayed(() -> checkIdle(check), DIRECT_MS + 3000);
    }

    @SuppressLint("MissingPermission")
    private void checkIdle(int check) {
        if (check != idleCheck || ch == null || !directAllowed() || startingGroup || reverseClient) return;
        currentGroup(group -> {
            if (check != idleCheck || ch == null || !directAllowed() || startingGroup || reverseClient) return;
            if (group == null || !group.isGroupOwner() || groupSsid == null || !groupSsid.equals(group.getNetworkName())) {
                Diag.log("direct", "skip pause, no matching group");
                return;
            }
            int wifi = wifiFrequency(), actual = frequency(group);
            boolean shared = sharedOnly(), empty = group.getClientList().isEmpty();
            if (!DirectChannel.canPause(wifi, actual, shared, empty)) {
                Diag.log("direct", "keep group Wi-Fi=" + wifi + " Direct=" + actual + " shared=" + shared + " empty=" + empty);
                return;
            }
            // Keep discovery and the same private credentials. A Bluetooth read
            // can now reopen this group while the guest tries the host addresses.
            Diag.log("direct", "pause empty group Wi-Fi=" + wifi + " Direct=" + actual);
            paused = true;
            resumeAfter = android.os.SystemClock.elapsedRealtime() + 500;
            String ssid = groupSsid;
            groupFreq = 0;
            directDetails.update(groupSsid, groupPass, 0);
            p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                public void onSuccess() {
                    Diag.log("direct", "empty group removed");
                    if (!paused && ssid.equals(groupSsid)) refreshDirect();
                }
                public void onFailure(int error) {
                    Diag.log("direct", "pause failed " + error);
                    if (paused && ssid.equals(groupSsid)) needDirect("remove failed");
                }
            });
        });
    }

    void needDirect(String reason) {
        if (groupPass == null || reverseClient) return;
        Diag.log("direct", "keep Direct available for " + reason);
        if (paused) {
            Diag.log("direct", "resume paused group");
            paused = false;
            String ssid = groupSsid;
            main.postDelayed(() -> {
                if (!paused && ssid.equals(groupSsid)) refreshDirect();
            }, Math.max(0, resumeAfter - android.os.SystemClock.elapsedRealtime()));
        }
        checkIdleLater();
    }

    private void refreshDirect() {
        if (paused || groupPass == null || ownRid == null || !wifiOn()) return;
        BleLink.Info info = new BleLink.Info();
        info.ssid = groupSsid;
        info.pass = groupPass;
        info.freq = groupFreq;
        refreshGroup(ownRid, info);
    }

    void retryDirect() {
        if (ownRid == null || reverseClient) return;
        if (groupPass == null) startDirectGroup(ownRid, false);
        else if (paused) needDirect("host retry");
        else refreshDirect();
    }

    private void startBleAdvert() {
        String rid = ownRid, name = advName;
        int port = advPort;
        if (rid == null || hidden) return;
        try {                                          // Bluetooth is extra: a failure must not stop the Huddle
            ble.advertise(rid, port, name, new BleLink.HostInfo() {
                @Override public BleLink.Info now() {
                    BleLink.Info i = new BleLink.Info();
                    i.lan = BleLink.localAddresses();
                    i.port = port;
                    i.ssid = groupSsid;
                    i.pass = groupPass;
                    i.freq = groupFreq;
                    if (i.pass != null) main.post(() -> {
                        if (!rid.equals(ownRid) || i.ssid == null || !i.ssid.equals(groupSsid)) return;
                        boolean waking = paused;
                        needDirect("Bluetooth request");
                        if (!waking) refreshGroup(rid, i);
                    });
                    i.psm = bluetoothPort();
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

    // Some phones retain the last group description after the radio has disconnected.
    @SuppressLint("MissingPermission")
    private void currentGroup(WifiP2pManager.GroupInfoListener listener) {
        p2p.requestConnectionInfo(ch, info -> {
            if (info == null || !info.groupFormed || ch == null) listener.onGroupInfoAvailable(null);
            else p2p.requestGroupInfo(ch, listener);
        });
    }

    private final java.util.Map<HostCore.Member, Runnable> pendingRoutes = new HashMap<>();

    // A request can arrive before Android publishes the group. Reply once, even on timeout.
    void whenDirectReady(HostCore.Member member, Runnable reply) {
        if (groupPass != null || ownRid == null || reverseClient || hotspotBusy.getAsBoolean()
                || !directAllowed() || !wifiOn()) { reply.run(); return; }
        if (!startingGroup) startDirectGroup(ownRid, false);
        pendingRoutes.put(member, reply);
        main.postDelayed(() -> { if (pendingRoutes.remove(member, reply)) reply.run(); }, 2400);
    }

    // Publish credentials only after Android reports a group owned by this room.
    private boolean startingGroup;
    private int groupAttempt;

    @SuppressLint("MissingPermission")
    private void refreshGroup(String rid, BleLink.Info info) {
        if (!rid.equals(ownRid) || !directAllowed() || startingGroup || channel() == null) return;
        currentGroup(group -> {
            if (paused || !rid.equals(ownRid) || !info.ssid.equals(groupSsid) || ch == null || startingGroup) return;
            if (group == null) {
                // Keep the same credentials so guests with no Bluetooth can still reconnect.
                createGroup(rid, info.ssid, info.pass);
            } else if (group.isGroupOwner() && groupSsid.equals(group.getNetworkName())) {
                if (groupFreq != frequency(group)) {
                    groupFreq = frequency(group);
                    directDetails.update(groupSsid, groupPass, groupFreq);
                }
                advertiseDirect();
                checkIdleLater();
            }
        });
    }

    private static int frequency(android.net.wifi.p2p.WifiP2pGroup group) {
        return Build.VERSION.SDK_INT >= 29 ? group.getFrequency() : 0;
    }

    private int wifiFrequency() {
        try {
            var wifi = app.getSystemService(android.net.wifi.WifiManager.class);
            if (wifi != null) return wifi.getConnectionInfo().getFrequency();
        } catch (RuntimeException ignored) { }
        return 0;
    }

    /** starting: hosting begins now, so no guest can use a group this phone is already in. */
    private void startDirectGroup(String rid, boolean starting) {
        if (hotspotBusy.getAsBoolean() || reverseClient || startingGroup || !wifiOn() || channel() == null || !directAllowed()) return;
        String ssid = "DIRECT-hd-" + randomText(4);
        String pass = randomText(12);
        currentGroup(group -> {
            if (!rid.equals(ownRid) || ch == null || startingGroup || reverseClient || hotspotBusy.getAsBoolean()) return;
            if (group != null && group.isGroupOwner() && groupSsid != null && groupSsid.equals(group.getNetworkName())) {
                refreshDirect();
                return;
            }
            // Never replace another app's group, or one with active listeners.
            if (group == null) createGroup(rid, ssid, pass);
            else if (group.isGroupOwner() && group.getNetworkName() != null && group.getNetworkName().startsWith("DIRECT-hd-")
                    && group.getClientList().isEmpty()) {
                p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                    public void onSuccess() { createGroup(rid, ssid, pass); }
                    public void onFailure(int error) { Diag.log("direct", "remove failed " + error); }
                });
            } else if (starting && !group.isGroupOwner() && !directJoined && group.getNetworkName() != null
                    && group.getNetworkName().startsWith("DIRECT-hd-")) {
                // This phone is only a member of another phone's Huddle group, left from an earlier visit
                // (for example before an app update). Hosting is just starting, so no guest uses it yet,
                // and this process did not join the group as a guest. Leaving it ends only our own
                // membership; the other phone keeps its group. Without this, the host has no Direct link.
                Log.i(TAG, "leaving an old Huddle group to host");
                p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                    public void onSuccess() { main.postDelayed(() -> createGroup(rid, ssid, pass), 400); }
                    public void onFailure(int error) { Diag.log("direct", "remove failed " + error); }
                });
            }
        });
    }

    private static final long SKIP_5GHZ_MS = 600_000;
    private long skip5GhzUntil;

    private void createGroup(String rid, String ssid, String pass) {
        var wifi = app.getSystemService(android.net.wifi.WifiManager.class);
        boolean fiveGhz = wifi != null && wifi.is5GHzBandSupported()
                && android.os.SystemClock.elapsedRealtime() >= skip5GhzUntil;
        createGroup(rid, ssid, pass, DirectChannel.plan(wifiFrequency(), fiveGhz), 0);
    }

    @SuppressLint("MissingPermission")
    private void createGroup(String rid, String ssid, String pass, int[] plan, int step) {
        if (Build.VERSION.SDK_INT < 29 || !rid.equals(ownRid) || hotspotBusy.getAsBoolean() || startingGroup || reverseClient || !directAllowed() || channel() == null) return;
        startingGroup = true;
        int attempt = ++groupAttempt;
        WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass)
                .enablePersistentMode(false);
        int channel = plan[step];
        String request = switch (channel) {
            case DirectChannel.AUTO -> "band=auto";
            case DirectChannel.BAND_2 -> "band=2.4 GHz";
            case DirectChannel.BAND_5 -> "band=5 GHz";
            default -> "requested MHz=" + channel;
        };
        Diag.log("direct", "create " + request + " Wi-Fi MHz=" + wifiFrequency());
        Runnable retry = () -> {
            if (attempt != groupAttempt) return;
            int failed = ++groupAttempt;
            startingGroup = false;
            // Some regions and radios refuse 5 GHz groups. Do not repeat that wait for every group.
            if (channel == DirectChannel.BAND_5) skip5GhzUntil = android.os.SystemClock.elapsedRealtime() + SKIP_5GHZ_MS;
            if (step + 1 == plan.length) {
                Diag.log("direct", "no more group attempts");
                return;
            }
            Diag.log("direct", "retry on the next band");
            main.postDelayed(() -> {
                if (failed == groupAttempt) createGroup(rid, ssid, pass, plan, step + 1);
            }, 600);
        };
        // A lost Android callback must not leave every later retry blocked by startingGroup.
        // The normal eight group checks take 4.8 seconds.
        main.postDelayed(() -> {
            if (attempt != groupAttempt || !startingGroup) return;
            Diag.log("direct", "create timed out " + request);
            if (ch != null && directAllowed()) p2p.cancelConnect(ch, null);
            retry.run();
        }, 6000);
        WifiP2pManager.ActionListener result = new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                Diag.log("direct", "create accepted " + request);
                if (attempt != groupAttempt) return;
                main.postDelayed(() -> checkGroup(attempt, ssid, pass, 0, retry), 600);
            }
            @Override public void onFailure(int reason) {
                if (attempt != groupAttempt) return;
                Diag.log("direct", "create failed " + reason + " " + request);
                if (reason == WifiP2pManager.BUSY) {
                    // Android can report BUSY even while the requested group is coming up.
                    checkGroup(attempt, ssid, pass, 5, retry);
                    return;
                }
                retry.run();
            }
        };
        try {
            switch (channel) {
                case DirectChannel.AUTO -> b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO);
                case DirectChannel.BAND_2 -> b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ);
                case DirectChannel.BAND_5 -> b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ);
                default -> b.setGroupOperatingFrequency(channel);
            }
            p2p.createGroup(ch, b.build(), result);
        } catch (IllegalArgumentException | SecurityException e) {
            Diag.log("direct", "create rejected " + request + " " + e.getClass().getSimpleName());
            retry.run();
        }
    }

    @SuppressLint("MissingPermission")
    private void checkGroup(int attempt, String ssid, String pass, int tries, Runnable retry) {
        if (attempt != groupAttempt || ch == null || !directAllowed()) return;
        currentGroup(group -> {
            if (attempt != groupAttempt || ch == null) return;
            if (group == null) {
                if (tries < 7) main.postDelayed(() -> checkGroup(attempt, ssid, pass, tries + 1, retry), 600);
                else {
                    Diag.log("direct", "group did not form");
                    p2p.cancelConnect(ch, null);
                    retry.run();
                }
                return;
            }
            startingGroup = false;
            if (!group.isGroupOwner() || !ssid.equals(group.getNetworkName())) {
                Diag.log("direct", "leave unrelated group alone");
                return;
            }
            groupSsid = ssid;
            groupPass = pass;
            groupFreq = frequency(group);
            directDetails.update(ssid, pass, groupFreq);
            var replies = new ArrayList<>(pendingRoutes.values());
            pendingRoutes.clear();
            replies.forEach(Runnable::run);
            Diag.log("direct", "group ready on " + groupFreq + " MHz, Wi-Fi MHz=" + wifiFrequency());
            advertiseDirect();
            checkIdleLater();
        });
    }

    @SuppressLint("MissingPermission")
    private void advertiseDirect() {
        if (hidden || ownRid == null || groupPass == null || ch == null || p2pService != null) return;
        HashMap<String, String> txt = new HashMap<>();
        txt.put("rid", ownRid);
        txt.put("n", advName);
        txt.put("p", String.valueOf(advPort));
        p2pService = WifiP2pDnsSdServiceInfo.newInstance(ownRid, TYPE, txt);
        p2p.addLocalService(ch, p2pService, null);
        main.post(stayVisible);
    }

    /** Keep the group alive. Without a Bluetooth signal, the host must also search now and then,
     * or other phones cannot see its room. That search takes the radio off the router channel. */
    private final Runnable stayVisible = new Runnable() {
        @SuppressLint("MissingPermission")
        @Override public void run() {
            if (p2pService == null || ch == null) return;
            refreshDirect();
            if (!ble.advertising()) try { p2p.discoverPeers(ch, null); } catch (Exception ignored) { }
            main.postDelayed(this, 30_000);
        }
    };

    // Some chips cannot broadcast a hotspot while an empty Direct group is
    // reserving the radio. Never remove a group that has connected listeners.
    @SuppressLint("MissingPermission")
    void prepareHotspot(Runnable ready) {
        idleCheck++;
        if (paused) {
            Diag.log("direct", "release paused group for hotspot or reverse Direct");
            paused = false;
            clearDirectDetails();
            ready.run();
            return;
        }
        if (ch == null || groupSsid == null || !directAllowed()) { ready.run(); return; }
        String rid = ownRid;
        currentGroup(group -> {
            if (rid == null || !rid.equals(ownRid)) return;
            if (group == null) { clearDirectDetails(); ready.run(); return; }
            if (!group.isGroupOwner() || groupSsid == null || !groupSsid.equals(group.getNetworkName())
                    || !group.getClientList().isEmpty()) { ready.run(); return; }
            clearDirectDetails();
            p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { main.postDelayed(ready, 450); }
                @Override public void onFailure(int reason) { Diag.log("direct", "remove failed " + reason); ready.run(); }
            });
        });
    }

    private void clearDirectDetails() {
        main.removeCallbacks(stayVisible);
        if (ch != null && p2pService != null) p2p.removeLocalService(ch, p2pService, null);
        p2pService = null;
        groupSsid = groupPass = null;
        groupFreq = 0;
        directDetails.update(null, null, 0);
    }

    void stopAdvertise() {
        pendingRoutes.clear();
        if (reverseClient) { reverseClient = false; disconnectDirect(); }
        groupAttempt++;
        if (startingGroup && ch != null) p2p.cancelConnect(ch, null);
        startingGroup = false;
        boolean ownsGroup = groupSsid != null && !paused;
        idleCheck++;
        paused = false;
        directHost = null;
        listeners = null;
        ownRid = null;
        directDetails = null;
        advOnBtLink = null;
        groupSsid = groupPass = null;
        groupFreq = 0;
        ble.stopAdvertise();
        closeListener();
        btPortChanged = null;
        main.removeCallbacks(stayVisible);
        if (nsdReg != null) { try { nsd.unregisterService(nsdReg); } catch (Exception ignored) { } nsdReg = null; }
        if (ch != null && p2pService != null) {
            p2p.removeLocalService(ch, p2pService, null);
            p2pService = null;
        }
        if (ch != null && ownsGroup) p2p.removeGroup(ch, null);
    }

    // ---- Joining (guest) ----

    /** Gets the host's addresses and Wi-Fi Direct password over Bluetooth, if it was found that way. */
    void prepare(Room r, Runnable done) { prepare(r, null, done); }

    void prepare(Room r, BleLink.Mine mine, Runnable done) {
        if (r.lan != null) { done.run(); return; }
        if (r.dev == null) {
            if (!ble.usable()) { done.run(); return; }
            // Found over Wi-Fi only, and that link failed: look for the same room over Bluetooth for a few seconds.
            pendingSearch = () -> {
                main.removeCallbacks(pendingSearch);
                pendingSearch = null;
                ble.stopScan();
                if (r.dev != null) refreshBluetooth(r, mine, done); else done.run();
            };
            ble.startScan(true, (rid, name, port, dev) -> { if (rid.equals(r.rid)) { r.dev = dev; pendingSearch.run(); } });
            main.postDelayed(pendingSearch, 3000);
            return;
        }
        refreshBluetooth(r, mine, done);
    }

    void refreshBluetooth(Room r, BleLink.Mine mine, Runnable done) {
        ble.fetch(r.dev, r.rid, r.port, mine, info -> {
            // Bluetooth can return a different instance of the same app on the host.
            if (info != null && (r.port == 0 || info.port == r.port)) {
                r.lan = info.lan;
                if (info.port > 0) r.port = info.port;
                r.ssid = info.ssid;
                r.freq = info.freq;
                r.udp = info.udp;
                r.udpSecret = info.udpSecret;
                r.pass = info.pass;
                r.psm = Build.VERSION.SDK_INT >= 29 ? info.psm : 0;
            }
            done.run();
        });
    }

    private Joined waitingDirect;
    private String pendingSsid;

    boolean directOwner(String ip) {
        return "192.168.49.1".equals(ip) || ip != null && ip.equals(joinedOwner);
    }

    // Keep a single deadline across the group lookup, Android callbacks and both scans.
    void connectDirect(Room room, Joined cb) {
        if (channel() == null || !directAllowed() || room.ssid == null || room.pass == null) {
            cb.done(null, false);
            return;
        }
        // An internet or Bluetooth join can finish while Android is still forming this group.
        // Hand the pending result to the approved session instead of restarting the radio.
        if (waitingDirect != null && room.ssid.equals(pendingSsid)) {
            waitingDirect = cb;
            return;
        }
        waitingDirect = cb;
        pendingSsid = room.ssid;
        if (!room.ssid.equals(joinedSsid)) joinedOwner = null;
        Room r = new Room(room.rid);
        r.ssid = room.ssid;
        r.pass = room.pass;
        r.freq = room.freq;
        int attempt = ++directAttempt;
        Joined finish = (ip, ok) -> {
            if (attempt != directAttempt) return;
            Joined listener = waitingDirect;
            waitingDirect = null;
            if (ok) {
                directAttempt++;
                if (!reverseClient) joinedOwner = ip;
            } else disconnectDirect();
            Diag.log("direct", ok ? "joined" : "join failed or timed out");
            listener.done(ip, ok);
        };
        main.postDelayed(() -> finish.done(null, false), DIRECT_MS);
        currentGroup(group -> {
            if (attempt != directAttempt) return;
            if (group != null && !group.isGroupOwner() && r.ssid.equals(group.getNetworkName())) {
                directJoined = true;
                joinedSsid = r.ssid;
                waitForLink(r, finish, attempt, ++scanAttempt);
            } else if (group == null) {
                joinGroup(r, finish, attempt, true);
            } else if (!reverseClient && group.getNetworkName() != null && group.getNetworkName().startsWith("DIRECT-hd-")
                    && (!group.isGroupOwner() || group.getClientList().isEmpty())) {
                p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                    @Override public void onSuccess() {
                        main.postDelayed(() -> joinGroup(r, finish, attempt, true), 400);
                    }
                    @Override public void onFailure(int reason) { Diag.log("direct", "remove failed " + reason); finish.done(null, false); }
                });
            } else finish.done(null, false);
        });
    }

    private int scanAttempt;

    @SuppressLint("MissingPermission")
    private void joinGroup(Room r, Joined cb, int attempt, boolean first) {
        if (attempt != directAttempt) return;
        if (Build.VERSION.SDK_INT < 29 || ch == null || !directAllowed()) { cb.done(null, false); return; }
        int scan = ++scanAttempt;
        boolean pinned = first && r.freq > 0;
        Runnable failed = () -> {
            if (attempt != directAttempt || scan != scanAttempt) return;
            scanAttempt++;
            if (!first || ch == null) { cb.done(null, false); return; }
            Diag.log("direct", "retry all channels");
            p2p.cancelConnect(ch, null);
            main.postDelayed(() -> joinGroup(r, cb, attempt, false), 450);
        };
        // Success only means Android accepted the request. Retry a silent failure too.
        if (first) main.postDelayed(() -> {
            if (attempt != directAttempt || scan != scanAttempt || ch == null) return;
            // The group can be ready before Android assigns the listener an address.
            // Cancelling here would tear down the connection we are waiting for.
            currentGroup(group -> {
                if (group == null || !r.ssid.equals(group.getNetworkName())) failed.run();
            });
        }, 3100);
        joinedSsid = r.ssid;
        directJoined = true;
        try {
            WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(r.ssid).setPassphrase(r.pass);
            if (pinned) b.setGroupOperatingFrequency(r.freq);
            Diag.log("direct", "join requested MHz=" + (pinned ? r.freq : 0));
            p2p.connect(ch, b.build(), new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { Diag.log("direct", "join accepted"); waitForLink(r, cb, attempt, scan); }
                @Override public void onFailure(int reason) { Diag.log("direct", "join failed " + reason); failed.run(); }
            });
        } catch (IllegalArgumentException | SecurityException e) { Diag.log("direct", e.getClass().getSimpleName()); failed.run(); }
    }

    @SuppressLint("MissingPermission")
    private void waitForLink(Room r, Joined cb, int attempt, int scan) {
        if (attempt != directAttempt || scan != scanAttempt) return;
        if (Build.VERSION.SDK_INT < 29 || ch == null || !directAllowed()) { cb.done(null, false); return; }
        p2p.requestConnectionInfo(ch, info -> {
            if (attempt != directAttempt || scan != scanAttempt || ch == null) return;
            Runnable again = () -> main.postDelayed(() -> waitForLink(r, cb, attempt, scan), 180);
            if (info == null || !info.groupFormed || info.isGroupOwner || info.groupOwnerAddress == null) {
                again.run();
                return;
            }
            p2p.requestGroupInfo(ch, group -> {
                if (attempt != directAttempt || scan != scanAttempt) return;
                if (group == null || !r.ssid.equals(group.getNetworkName())) { again.run(); return; }
                String name = group.getInterface();
                checks.execute(() -> {
                    String local = directAddress(name, info.groupOwnerAddress);
                    main.post(() -> {
                        if (attempt != directAttempt || scan != scanAttempt) return;
                        if (local == null) { again.run(); return; }
                        Diag.log("direct", "address ready MHz=" + frequency(group));
                        cb.done(reverseClient ? local : info.groupOwnerAddress.getHostAddress(), true);
                    });
                });
            });
        });
    }

    // A group alone is insufficient. Wait for the client's address on the Direct interface.
    private static String directAddress(String name, InetAddress owner) {
        if (name == null || !(owner instanceof java.net.Inet4Address)) return null;
        try {
            var iface = java.net.NetworkInterface.getByName(name);
            if (iface != null) for (var address : iface.getInterfaceAddresses()) {
                var ip = address.getAddress();
                int prefix = address.getNetworkPrefixLength();
                if (ip instanceof java.net.Inet4Address && ip.isSiteLocalAddress() && !owner.equals(ip)
                        && prefix > 0 && prefix <= 32 && Net.samePrefix(ip, owner, prefix))
                    return ip.getHostAddress();
            }
        } catch (java.net.SocketException | SecurityException ignored) { }
        return null;
    }

    // Only the two approved peers receive the temporary credentials. No public discovery.
    @SuppressLint("MissingPermission")
    void createReverse(java.util.function.Consumer<Room> done) {
        if (ownRid != null || channel() == null || !directAllowed() || !wifiOn()) { done.accept(null); return; }
        if (waitingDirect != null) { done.accept(null); return; }
        int attempt = ++directAttempt;
        java.util.function.Consumer<Room> finish = room -> {
            if (attempt != directAttempt) return;
            if (room == null) disconnectDirect();
            else directAttempt++;
            done.accept(room);
        };
        main.postDelayed(() -> finish.accept(null), 4800);
        currentGroup(group -> {
            if (attempt != directAttempt) return;
            if (group != null || ch == null || !directAllowed()) { finish.accept(null); return; }
            Room r = new Room("");
            joinedSsid = r.ssid = "DIRECT-hd-" + randomText(4);
            r.pass = randomText(12);
            directJoined = true;
            createReverseGroup(r, attempt, wifiFrequency(), finish);
        });
    }

    @SuppressLint("MissingPermission")
    private void createReverseGroup(Room r, int attempt, int freq, java.util.function.Consumer<Room> finish) {
        if (Build.VERSION.SDK_INT < 29 || attempt != directAttempt || ch == null || !directAllowed()) return;
        // Give single-radio listeners a chance to keep their router on the same channel.
        boolean pinned = freq >= 2412 && freq <= 2472;
        WifiP2pConfig.Builder config = new WifiP2pConfig.Builder().setNetworkName(r.ssid)
                .setPassphrase(r.pass).enablePersistentMode(false);
        if (pinned) config.setGroupOperatingFrequency(freq);
        p2p.createGroup(ch, config.build(), new WifiP2pManager.ActionListener() {
            @Override public void onFailure(int error) {
                Diag.log("direct", "reverse group failed " + error + " requested MHz=" + freq);
                if (pinned) main.postDelayed(() -> createReverseGroup(r, attempt, 0, finish), 400);
                else finish.accept(null);
            }
            @Override public void onSuccess() { checkReverse(attempt, r, finish); }
        });
    }

    private String reverseGateway;
    String reverseGateway() { return reverseGateway; }

    private void checkReverse(int attempt, Room r, java.util.function.Consumer<Room> finish) {
        if (attempt != directAttempt || ch == null) return;
        currentGroup(group -> {
            if (attempt != directAttempt) return;
            if (group != null && ch != null && group.isGroupOwner() && r.ssid.equals(group.getNetworkName())) {
                r.freq = frequency(group);
                Diag.log("direct", "reverse group ready MHz=" + r.freq);
                p2p.requestConnectionInfo(ch, info -> {
                    if (attempt != directAttempt) return;
                    if (info == null || !info.isGroupOwner || info.groupOwnerAddress == null) {
                        finish.accept(null);
                        return;
                    }
                    reverseGateway = info.groupOwnerAddress.getHostAddress();
                    finish.accept(r);
                });
            } else main.postDelayed(() -> checkReverse(attempt, r, finish), 180);
        });
    }

    void joinReverse(Room r, Joined done) {
        if (startingGroup || reverseClient || !wifiOn() || !directAllowed()) { done.done(null, false); return; }
        reverseClient = true;
        int attempt = directAttempt;
        prepareHotspot(() -> {
            if (!reverseClient || attempt != directAttempt) return;
            if (groupSsid != null) { done.done(null, false); return; }
            connectDirect(r, done);
        });
    }

    void endReverse() {
        if (!reverseClient) return;
        reverseClient = false;
        disconnectDirect();
        String rid = ownRid;
        main.postDelayed(() -> {
            if (rid != null && rid.equals(ownRid) && groupSsid == null) startDirectGroup(rid, false);
        }, 800);
    }

    void disconnectDirect() {
        directAttempt++;
        waitingDirect = null;
        joinedOwner = null;
        reverseGateway = null;
        if (!directJoined) return;
        directJoined = false;
        String ssid = joinedSsid;
        joinedSsid = null;
        if (ch == null || !directAllowed()) return;
        p2p.cancelConnect(ch, null);
        currentGroup(group -> {
            if (!directJoined && ch != null && group != null && ssid != null
                    && ssid.equals(group.getNetworkName())) p2p.removeGroup(ch, null);
        });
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
