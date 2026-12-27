package dev.player.huddle;

import dev.player.updates.CallLibrary;
import dev.player.huddle.core.Diag;
import android.content.Context;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.PeerConnection;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One invite per guest. The URL fragment never goes to the coordinator. */
final class RemoteInvite implements Link.Dialer {
    static final String SITE = "https://muse-huddle.haseebullahbutt-muse.workers.dev";
    static final String PREFIX = SITE + "/join#";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ExecutorService io = Executors.newCachedThreadPool();
    private final Context app;
    private final HostCore host;
    private final String key, token = random(), base;
    private volatile RemotePeer peer;
    private volatile RemoteRelay relay;
    private volatile boolean closed;
    private volatile boolean expired;
    private final AtomicBoolean mailbox = new AtomicBoolean();

    static String parse(String url) {
        for (String prefix : new String[]{PREFIX, "musehuddle://join/"})
            if (url.startsWith(prefix) && url.substring(prefix.length()).matches("[a-zA-Z0-9_-]{43}"))
                return url.substring(prefix.length());
        return null;
    }

    RemoteInvite(Context app, HostCore host, String invite) {
        this.app = app;
        this.host = host;
        CallLibrary.want(app);
        key = host == null ? invite : random();
        try { base = SITE + "/v1/" + text(MessageDigest.getInstance("SHA-256").digest(bytes(key))) + "/"; }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String text(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    private static byte[] bytes(String s) { return Base64.getUrlDecoder().decode(s); }
    private static String random() { byte[] b = new byte[32]; RANDOM.nextBytes(b); return text(b); }

    private String crypt(boolean seal, String scope, String value) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] input = seal ? value.getBytes(StandardCharsets.UTF_8) : bytes(value);
        byte[] iv = new byte[12];
        if (seal) RANDOM.nextBytes(iv);
        else System.arraycopy(input, 0, iv, 0, iv.length);
        c.init(seal ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(bytes(key), "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        if (!seal) return new String(c.doFinal(input, 12, input.length - 12), StandardCharsets.UTF_8);
        byte[] cipher = c.doFinal(input), data = Arrays.copyOf(iv, 12 + cipher.length);
        System.arraycopy(cipher, 0, data, 12, cipher.length);
        return text(data);
    }

    private JSONObject post(String op, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + op).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(6000);
            c.setReadTimeout(op.equals("listen") || op.equals("wait") ? 24000 : 8000);
            c.setRequestMethod("POST");
            c.setRequestProperty("X-Muse-Token", token);
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) { out.write(data); }
            int status = c.getResponseCode();
            if (status == 410 || status == 403 && op.equals("offer")) expired = true;
            if (status != 200) throw new IOException("Invite service " + status);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] block = new byte[4096];
                int n;
                while ((n = in.read(block)) > 0) {
                    if (buf.size() + n > 65536) throw new IOException("Oversized response");
                    buf.write(block, 0, n);
                }
                return new JSONObject(buf.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }

    private RemotePeer createPeer() throws Exception {
        if (!CallLibrary.ready(app)) throw new IOException("No call library yet");     // the relay is faster than waiting
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer());
        try {
            JSONArray ice = post("ice", new JSONObject()).optJSONArray("iceServers");
            for (int i = 0; ice != null && i < ice.length(); i++) {
                JSONObject server = ice.getJSONObject(i);
                JSONArray urls = server.optJSONArray("urls");
                if (urls == null) urls = new JSONArray().put(server.optString("urls"));
                for (int j = 0; j < urls.length(); j++) {
                    String url = urls.getString(j);
                    if (url.startsWith("turn:") || url.startsWith("turns:"))
                        servers.add(PeerConnection.IceServer.builder(url).setUsername(server.getString("username"))
                                .setPassword(server.getString("credential")).createIceServer());
                }
            }
        } catch (Exception unavailable) { /* A direct path can still work. */ }
        if (closed || expired) throw new IOException("Invite closed");
        if (relay != null) { relay.close(); relay = null; }
        RemotePeer next = new RemotePeer(app, host, servers);
        RemotePeer old = peer;
        peer = next;
        if (old != null) old.close();
        if (closed) { next.close(); throw new IOException("Cancelled"); }
        return next;
    }

    void publish(java.util.function.Consumer<String> done) {
        io.execute(() -> {
            if (closed) return;
            try { post("create", new JSONObject()); }
            catch (Exception e) {
                Diag.log("invite", "creation failed " + e.getClass().getSimpleName());
                done.accept(null);
                return;
            }
            Diag.log("invite", "created");
            mailbox.set(true);
            if (closed) { removeMailbox(); return; }
            done.accept(PREFIX + key);
            // The long-lived listener must not keep the screen's callback.
            io.execute(this::listen);
        });
    }

    // Either phone can lack a working WebRTC library. Agree on the relay in
    // the same exchange instead of leaving the other phone waiting for an answer.
    private String description(String offer) throws Exception {
        try {
            RemotePeer p = createPeer();
            if (offer != null) p.remote(offer);
            return p.local();
        } catch (InterruptedException e) { throw e; }
        catch (Exception | LinkageError unavailable) {
            if (closed || expired) throw new IOException("Invite closed", unavailable);
            Diag.log("route", "WebRTC unavailable on this phone, using relay " + unavailable.getClass().getSimpleName());
            if (peer != null) peer.close();
            return "relay";
        }
    }

    private void listen() {
        String last = "";
        while (!closed && !expired) {
            try {
                JSONObject msg = post("listen", new JSONObject().put("id", last));
                if (!msg.has("id") || closed) continue;
                last = msg.getString("id");
                String offer = crypt(false, "offer"+last, msg.getString("data"));
                String local = "relay".equals(offer) ? "relay" : description(offer);
                if ("relay".equals(local)) openRelay(last);
                String answer = crypt(true, "answer"+last, local);
                post("answer", new JSONObject().put("id",last).put("data",answer));
            } catch (Exception | LinkageError e) {
                if (!closed && !expired) android.os.SystemClock.sleep(1500);
            }
        }

    }

    private RemoteRelay openRelay(String id) throws IOException {
        if (closed || expired) throw new IOException("Invite closed");
        if (peer != null) { peer.close(); peer = null; }
        if (relay != null) relay.close();
        Diag.log("route", "opening relay");
        RemoteRelay next = new RemoteRelay(host, bytes(key), base+"pipe", token, id);
        relay = next;
        if (closed) { next.close(); throw new IOException("Cancelled"); }
        return next;
    }

    private String exchange(String id, String local) throws Exception {
        String offer = crypt(true, "offer"+id, local);
        post("offer", new JSONObject().put("id",id).put("data",offer));
        JSONObject reply = post("wait", new JSONObject().put("id",id));
        if (!id.equals(reply.optString("id"))) throw new IOException("No answer");
        return crypt(false, "answer"+id, reply.getString("data"));
    }

    @Override public synchronized Link dial() throws IOException {
        if (closed || expired) throw new IOException("Expired");
        RemotePeer p = null;
        try {
            Diag.log("route", "trying WebRTC");
            String id = random(), local = description(null);
            p = peer;
            String answer = exchange(id, local);
            if ("relay".equals(answer)) return openRelay(id).open();
            if (p == null || "relay".equals(local)) throw new IOException("Relay unavailable");
            try {
                p.remote(answer);
                return p.control();
            } catch (InterruptedException e) { throw e; }
            catch (Exception | LinkageError blocked) {
                Diag.log("route", "WebRTC unavailable, trying relay");
                p.close();
                if (closed || expired) throw blocked;
                id = random();
                if (!"relay".equals(exchange(id, "relay"))) throw blocked;
                return openRelay(id).open();
            }
        } catch (Exception | LinkageError e) {
            if (p != null) p.close();
            Diag.log("route", "remote join failed " + e.getClass().getSimpleName());
            throw new IOException("Cannot reach this Huddle", e);
        }
    }

    @Override public Link transfer() throws IOException {
        RemoteRelay fallback = relay;
        if (fallback != null) return fallback.open();
        RemotePeer p = peer;
        if (p == null || !p.connected()) throw new IOException("Disconnected");
        return p.transfer();
    }

    boolean expired() { return expired || closed; }

    // A cancelled request may still be creating its mailbox. Remove it once creation finishes.
    private void removeMailbox() {
        if (mailbox.getAndSet(false)) io.execute(() -> {
            try { post("close", new JSONObject()); } catch (Exception ignored) {}
        });
    }

    void close() {
        closed = true;
        removeMailbox();
        // Allow the encrypted leave or end message to drain first.
        RemotePeer p = peer;
        RemoteRelay r = relay;
        if (p != null || r != null) io.execute(() -> {
            android.os.SystemClock.sleep(500);
            if (p != null) p.close();
            if (r != null) r.close();
        });
    }
}
