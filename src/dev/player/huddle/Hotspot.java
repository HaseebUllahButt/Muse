package dev.player.huddle;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import dev.player.huddle.core.Msg;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashSet;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Local-only Wi-Fi for admitted guests when a Direct group cannot be reached. */
final class Hotspot {
    private static final String TAG = "HuddleSpot";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WifiManager wifi;
    private final ConnectivityManager cm;
    private final HashSet<HostCore.Member> pending = new HashSet<>();
    private WifiManager.LocalOnlyHotspotReservation reservation;
    private WifiManager.LocalOnlyHotspotCallback starting;
    private ConnectivityManager.NetworkCallback joining;
    private int generation;

    Hotspot(Context app) {
        wifi = app.getSystemService(WifiManager.class);
        cm = app.getSystemService(ConnectivityManager.class);
    }

    boolean joining() { return joining != null && !connected; }
    private boolean connected;

    boolean active() { return reservation != null; }

    @SuppressLint("MissingPermission")
    void offer(HostCore session, HostCore.Member member) {
        if (!session.members.contains(member)) return;
        if (reservation != null) { share(session, member); return; }
        pending.add(member);
        if (starting != null) return;
        int id = ++generation;
        starting = new WifiManager.LocalOnlyHotspotCallback() {
            @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                if (generation != id || starting != this) { r.close(); return; }
                reservation = r;
                starting = null;
                Log.i(TAG, "local hotspot ready");
                for (HostCore.Member m : pending) share(session, m);
                pending.clear();
            }
            @Override public void onStopped() {
                if (generation == id) { reservation = null; starting = null; Log.i(TAG, "hotspot stopped"); }
            }
            @Override public void onFailed(int reason) {
                if (generation != id || starting != this) return;
                Log.w(TAG, "hotspot unavailable " + reason);
                starting = null;
                for (HostCore.Member m : pending) m.offerHotspot(null, null, 0, false);
                pending.clear();
            }
        };
        WifiManager.LocalOnlyHotspotCallback callback = starting;
        main.postDelayed(() -> callback.onFailed(-1), 10000);
        try { wifi.startLocalOnlyHotspot(callback, main); }
        catch (RuntimeException e) { callback.onFailed(-2); }
    }

    private void share(HostCore session, HostCore.Member member) {
        if (!session.members.contains(member)) return;
        SoftApConfiguration cfg = reservation.getSoftApConfiguration();
        if (cfg == null || cfg.getSsid() == null || cfg.getPassphrase() == null) {
            member.offerHotspot(null, null, 0, false);
            return;
        }
        member.offerHotspot(cfg.getSsid(), cfg.getPassphrase(), session.port(),
                cfg.getSecurityType() == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE);
    }

    // Android assigns the address. Never assume the hotspot is 192.168.43.1.
    private static Inet4Address gateway(LinkProperties props) {
        if (props.getDhcpServerAddress() != null) return props.getDhcpServerAddress();
        for (RouteInfo r : props.getRoutes())
            if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address ip) return ip;
        return null;
    }

    @SuppressLint("MissingPermission")
    void join(GuestCore guest, Msg offer, Executor work, Consumer<Boolean> result) {
        String ticket = offer.str("ticket");
        int port = offer.integer("port");
        if (ticket.isEmpty() || port <= 0 || port > 65535) { result.accept(false); return; }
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
                    main.post(() -> {
                        if (joining != this) { if (ok) guest.hotspotLost(); return; }
                        connected = attached = ok;
                        if (!ok) releaseNetwork();
                        result.accept(ok);
                    });
                });
            }
            @Override public void onLost(Network network) { onUnavailable(); }
            @Override public void onUnavailable() {
                if (joining != this) return;
                releaseNetwork();
                if (attached) guest.hotspotLost();
                else result.accept(false);
            }
        };
        try {
            WifiNetworkSpecifier.Builder spec = new WifiNetworkSpecifier.Builder().setSsid(offer.str("ssid"));
            if (offer.bool("wpa3")) spec.setWpa3Passphrase(offer.str("password"));
            else spec.setWpa2Passphrase(offer.str("password"));
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec.build()).build();
            ConnectivityManager.NetworkCallback callback = joining;
            cm.requestNetwork(req, callback, main, 55000);
            // An available network without a usable gateway never triggers the
            // system timeout. Do not leave the song waiting in that case.
            main.postDelayed(() -> {
                if (joining == callback && !connected) callback.onUnavailable();
            }, 60000);
        } catch (RuntimeException e) { joining.onUnavailable(); }
    }

    void releaseNetwork() {
        ConnectivityManager.NetworkCallback cb = joining;
        joining = null;
        connected = false;
        if (cb != null) try { cm.unregisterNetworkCallback(cb); } catch (RuntimeException ignored) {}
    }

    void close() {
        generation++;
        pending.clear();
        starting = null;
        if (reservation != null) { reservation.close(); reservation = null; }
        releaseNetwork();
    }
}
