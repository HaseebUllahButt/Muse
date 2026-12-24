package dev.player.huddle;

import dev.player.huddle.core.Diag;
import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Handler;
import android.os.Looper;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import dev.player.huddle.core.Msg;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Local-only Wi-Fi for admitted guests when a Direct group cannot be reached. */
final class Hotspot {
    private final Handler main = new Handler(Looper.getMainLooper());
    /** A hung Wi-Fi service can block these calls for many seconds. Keep them off the main thread, in order. */
    private static final java.util.concurrent.ExecutorService WIFI = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "huddle-spot");
        t.setDaemon(true);
        return t;
    });
    private final WifiManager wifi;
    private final ConnectivityManager cm;
    private final ArrayList<Consumer<Ap>> pending = new ArrayList<>();
    private HostCore.Member peer;
    private boolean upgraded;
    private WifiManager.LocalOnlyHotspotReservation reservation;
    private WifiManager.LocalOnlyHotspotCallback starting;
    private ConnectivityManager.NetworkCallback joining;
    private int generation;
    private int lastOffer;
    private final java.util.Set<HostCore.Member> invited = new java.util.HashSet<>();

    Hotspot(Context app) {
        wifi = app.getSystemService(WifiManager.class);
        cm = app.getSystemService(ConnectivityManager.class);
    }

    boolean joining() { return joining != null && !connected; }
    private boolean connected;

    boolean active() { return reservation != null; }
    boolean busy() { return active() || starting != null || joining != null; }

    /** True if this phone must leave its router to make or join a local hotspot. */
    @SuppressWarnings("deprecation")
    boolean dropsWifi(boolean making) {
        try {
            if (wifi.getConnectionInfo().getFrequency() <= 0) return false;
            return making ? android.os.Build.VERSION.SDK_INT < 30 || !wifi.isStaApConcurrencySupported()
                    : android.os.Build.VERSION.SDK_INT < 31 || !wifi.isStaConcurrencyForLocalOnlyConnectionsSupported();
        } catch (RuntimeException e) { return true; }
    }

    void offer(HostCore session, HostCore.Member member) {
        if (!session.members.contains(member) || peer != null) {
            member.offerHotspot(null, null, 0, false);
            return;
        }
        start(cfg -> {
            if (!valid(cfg)) { member.offerHotspot(null, null, 0, false); return; }
            if (session.members.contains(member)) {
                invited.add(member);
                member.offerHotspot(cfg.ssid(), cfg.pass(), session.port(), cfg.wpa3());
            }
            // An abandoned Android join prompt must not reserve Wi-Fi for the rest of the room.
            int attempt = ++lastOffer;
            main.postDelayed(() -> {
                if (attempt != lastOffer || !active()) return;
                invited.removeIf(m -> !session.members.contains(m) || !m.hotspot || m.lan || m.conn.link.internet());
                if (invited.isEmpty()) close();
            }, 70000);
        });
    }

    void offerAsGuest(GuestCore guest, Runnable unavailable) {
        start(cfg -> {
            if (!valid(cfg)) { close(); unavailable.run(); return; }
            guest.offerHotspot(cfg.ssid(), cfg.pass(), cfg.wpa3());
        });
    }

    /** Hotspot name, password and WPA3 use. */
    private record Ap(String ssid, String pass, boolean wpa3) {}

    @SuppressWarnings("deprecation")
    private static Ap ap(WifiManager.LocalOnlyHotspotReservation r) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            SoftApConfiguration c = r.getSoftApConfiguration();
            return new Ap(c.getSsid(), c.getPassphrase(), c.getSecurityType() == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE);
        }
        WifiConfiguration c = r.getWifiConfiguration();
        return c == null ? null : new Ap(unquote(c.SSID), unquote(c.preSharedKey), false);
    }

    private static String unquote(String s) {
        return s != null && s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    private boolean valid(Ap cfg) {
        return cfg != null && cfg.ssid() != null && cfg.pass() != null;
    }

    private void complete(Ap cfg) {
        var callbacks = new ArrayList<>(pending);
        pending.clear();
        for (var callback : callbacks) callback.accept(cfg);
    }

    @SuppressLint("MissingPermission")
    private void start(Consumer<Ap> result) {
        if (reservation != null) { result.accept(ap(reservation)); return; }
        pending.add(result);
        if (starting != null) return;
        int id = ++generation;
        Diag.log("hotspot", "start requested");
        starting = new WifiManager.LocalOnlyHotspotCallback() {
            @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                if (generation != id || starting != this) { WIFI.execute(r::close); return; }
                reservation = r;
                starting = null;
                Diag.log("hotspot", "local hotspot ready");
                complete(ap(r));
            }
            @Override public void onStopped() {
                if (generation == id) { reservation = null; starting = null; Diag.log("hotspot", "hotspot stopped"); }
            }
            @Override public void onFailed(int reason) {
                if (generation != id || starting != this) return;
                Diag.log("hotspot", "hotspot unavailable " + reason);
                starting = null;
                complete(null);
            }
        };
        WifiManager.LocalOnlyHotspotCallback callback = starting;
        main.postDelayed(() -> callback.onFailed(-1), 10000);
        WIFI.execute(() -> {
            try { wifi.startLocalOnlyHotspot(callback, main); }
            catch (RuntimeException e) {
                Diag.log("hotspot", "Hotspot request rejected: " + e.getClass().getSimpleName());
                main.post(() -> callback.onFailed(-2));
            }
        });
    }

    // Only the Wi-Fi roles change. The room owner still serves the song and clock.
    void joinGuest(HostCore session, HostCore.Member member, Msg offer) {
        if (!session.members.contains(member)) return;
        if (peer != null || active() || starting != null || session.members.size() != 1) {
            member.offerHotspot(null, null, 0, false);
            return;
        }
        peer = member;
        joining = new ConnectivityManager.NetworkCallback() {
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties props) {
                if (joining != this || connected) return;
                Inet4Address gateway = gateway(props);
                if (gateway == null) return;
                for (var addr : props.getLinkAddresses()) {
                    if (!(addr.getAddress() instanceof Inet4Address ip)) continue;
                    connected = true;
                    member.hotspotAddress(ip.getHostAddress(), gateway.getHostAddress(), session.port());
                    main.postDelayed(() -> {
                        if (joining == this && !member.hotspot) releaseNetwork();
                    }, 10000);
                    return;
                }
            }
            @Override public void onLost(Network network) { Diag.log("hotspot", "network lost"); onUnavailable(); }
            @Override public void onUnavailable() {
                if (joining != this) return;
                Diag.log("hotspot", "network unavailable");
                if (!connected) member.offerHotspot(null, null, 0, false);
                releaseNetwork();
            }
        };
        requestNetwork(offer);
    }

    void membersChanged(HostCore session) {
        if (active() && invited.removeIf(m -> !session.members.contains(m)) && invited.isEmpty()) close();
        if (peer == null) return;
        if (!session.members.contains(peer) || (upgraded && !peer.hotspot)) releaseNetwork();
        else if (peer.hotspot) upgraded = true;
    }

    boolean usingGuest() { return peer != null && peer.hotspot; }

    static Link.Tcp dialFromHotspot(Msg offer, int port) throws IOException {
        // Accept only a local client on our own hotspot subnet. Never resolve a peer-supplied name.
        String address = offer.str("address"), gateway = offer.str("gateway");
        if (!(Net.numeric(address) instanceof Inet4Address host)
                || !(Net.numeric(gateway) instanceof Inet4Address local)
                || !local.isSiteLocalAddress() || host.equals(local)
                || NetworkInterface.getByInetAddress(local) == null
                || !Net.samePrefix(local, host, 24))
            throw new IOException("Invalid hotspot address");
        Socket socket = new Socket();
        try {
            socket.bind(new InetSocketAddress(local, 0));
            socket.connect(new InetSocketAddress(host, port), 3500);
            socket.setSoTimeout(7000);
            return new Link.Tcp(socket);
        } catch (IOException e) { socket.close(); throw e; }
    }

    // Android assigns the address. Never assume the hotspot is 192.168.43.1.
    private static Inet4Address gateway(LinkProperties props) {
        if (android.os.Build.VERSION.SDK_INT >= 30 && props.getDhcpServerAddress() != null) return props.getDhcpServerAddress();
        for (RouteInfo r : props.getRoutes())
            if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address ip) return ip;
        return null;
    }

    void join(GuestCore guest, Msg offer, Executor work, Consumer<Boolean> result) {
        String ticket = offer.str("ticket");
        int port = offer.integer("port");
        if (ticket.isEmpty() || port <= 0 || port > 65535) { result.accept(false); return; }
        if (active()) {
            int id = generation;
            work.execute(() -> {
                boolean ok = guest.upgrade(() -> dialFromHotspot(offer, port), ticket);
                main.post(() -> {
                    if (id == generation) result.accept(ok);
                    else if (ok) guest.hotspotLost();
                });
            });
            return;
        }
        joining = new ConnectivityManager.NetworkCallback() {
            boolean dialing, attached;
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties props) {
                if (joining != this || dialing) return;
                Inet4Address host = gateway(props);
                if (host == null) return;
                dialing = true;
                Link.Dialer path = () -> {
                    Socket socket = network.getSocketFactory().createSocket();
                    try {
                        socket.connect(new InetSocketAddress(host, port), 3500);
                        socket.setSoTimeout(7000);
                        return new Link.Tcp(socket);
                    } catch (IOException e) { socket.close(); throw e; }
                };
                work.execute(() -> {
                    boolean ok = guest.upgrade(path, ticket);
                    Diag.log("hotspot", ok ? "upgraded" : "upgrade failed");
                    main.post(() -> {
                        if (joining != this) { if (ok) guest.hotspotLost(); return; }
                        connected = attached = ok;
                        if (!ok) releaseNetwork();
                        result.accept(ok);
                    });
                });
            }
            @Override public void onLost(Network network) { Diag.log("hotspot", "network lost"); onUnavailable(); }
            @Override public void onUnavailable() {
                if (joining != this) return;
                Diag.log("hotspot", "network unavailable");
                releaseNetwork();
                if (attached) guest.hotspotLost();
                else result.accept(false);
            }
        };
        requestNetwork(offer);
    }

    @SuppressLint("MissingPermission")
    private void requestNetwork(Msg offer) {
        Diag.log("hotspot", "join requested");
        ConnectivityManager.NetworkCallback callback = joining;
        if (android.os.Build.VERSION.SDK_INT < 29) { callback.onUnavailable(); return; }
        try {
            WifiNetworkSpecifier.Builder spec = new WifiNetworkSpecifier.Builder().setSsid(offer.str("ssid"));
            if (offer.bool("wpa3")) spec.setWpa3Passphrase(offer.str("password"));
            else spec.setWpa2Passphrase(offer.str("password"));
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec.build()).build();
            WIFI.execute(() -> {
                try { cm.requestNetwork(req, callback, main, 55000); }
                catch (RuntimeException e) { main.post(callback::onUnavailable); }
            });
            // An available network without a usable gateway never triggers the
            // system timeout. Do not leave the song waiting in that case.
            main.postDelayed(() -> {
                if (joining == callback && !connected) callback.onUnavailable();
            }, 60000);
        } catch (RuntimeException e) { callback.onUnavailable(); }
    }

    private void releaseNetwork() {
        ConnectivityManager.NetworkCallback cb = joining;
        peer = null;
        upgraded = false;
        joining = null;
        connected = false;
        if (cb != null) WIFI.execute(() -> {
            try { cm.unregisterNetworkCallback(cb); } catch (RuntimeException ignored) {}
        });
    }

    void close() {
        generation++;
        lastOffer++;
        invited.clear();
        pending.clear();
        starting = null;
        if (reservation != null) {
            WifiManager.LocalOnlyHotspotReservation r = reservation;
            reservation = null;
            WIFI.execute(r::close);
        }
        releaseNetwork();
    }
}
