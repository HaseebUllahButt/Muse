package dev.player.huddle.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

/** A control link to one phone. Messages arrive on the link's own thread. */
public final class Conn {
    public interface Handler {
        void onMsg(Conn c, Msg m);
        void onClosed(Conn c);
    }

    public final Link link;
    private final DataInputStream in;
    private final DataOutputStream out;
    private volatile Handler handler;
    private volatile boolean closed;
    /** Free slot for the owner (for example the member record). */
    public volatile Object tag;
    volatile boolean acceptsLogs;

    /** The same 4 digits show on both phones when the link is safe. */
    public final int code;
    private final byte[] binding;

    /** Prove membership on this new link without sending the previous link's token. */
    String resumeProof(String token) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(token.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.Base64.getEncoder().encodeToString(mac.doFinal(binding));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    /** Opens a locked link over a Wi-Fi socket. server = this side accepted the link. */
    public Conn(Socket s, boolean server) throws IOException { this(new Link.Tcp(s), server); }

    /** Opens a locked link over any link. */
    public Conn(Link l, boolean server) throws IOException {
        link = l;
        Secure sec = Secure.handshake(new BufferedInputStream(l.input(), 128 * 1024),
                new BufferedOutputStream(l.output(), 128 * 1024), server, l.inviteKey());
        code = sec.code;
        binding = sec.binding;
        in = new DataInputStream(sec.in);
        out = new DataOutputStream(sec.out);
    }

    /** The input, for file bytes after a header message. */
    java.io.InputStream input() { return in; }

    /** The output, for file bytes after a header message. Flush when done. */
    java.io.OutputStream output() { return out; }

    /** Reads the first message before the reader thread starts. */
    Msg readOne() throws IOException { return Msg.read(in); }

    public void start(Handler h) {
        handler = h;
        Thread t = new Thread(() -> {
            try {
                while (!closed) {
                    Msg m = Msg.read(in);
                    lastIn = System.nanoTime();
                    if ("voice".equals(m.type)) lastVoice = lastIn;
                    handler.onMsg(this, m);
                }
            } catch (IOException e) {
                if (!closed) Diag.log("link", link.route() + " read stopped " + e.getClass().getSimpleName());
            } finally {
                close();
            }
        }, "huddle-conn");
        t.setDaemon(true);
        t.start();
    }

    private volatile long lastIn = System.nanoTime(), idleNs;
    // Even a paused guest sends a ping about once per second.
    boolean responding(long now) { return !closed && now - lastIn < 4_000_000_000L; }
    private static final java.util.Set<Conn> watched = new java.util.HashSet<>();
    private static Thread watchdog;

    /**
     * Closes the link if nothing arrives for this long. A phone that walks out of range
     * sends no "goodbye", so without this the other side would wait for ever.
     */
    public void setIdleLimit(int ms) {
        synchronized (watched) {
            if (closed) return;
            idleNs = ms * 1_000_000L;
            lastIn = System.nanoTime();
            watched.add(this);
            watched.notifyAll();
            if (watchdog != null) return;
            watchdog = new Thread(Conn::watchIdle, "huddle-idle");
            watchdog.setDaemon(true);
            watchdog.start();
        }
    }

    /** Sleeps until the first link could run out of time. Ends when no link is left. */
    private static void watchIdle() {
        java.util.List<Conn> silent = new java.util.ArrayList<>();
        while (true) {
            synchronized (watched) {
                long now = System.nanoTime(), wait = Long.MAX_VALUE;
                for (var it = watched.iterator(); it.hasNext();) {
                    Conn c = it.next();
                    long left = c.idleNs - (now - c.lastIn);
                    if (left <= 0) {
                        it.remove();
                        silent.add(c);
                    } else wait = Math.min(wait, left);
                }
                if (silent.isEmpty()) {
                    if (watched.isEmpty()) { watchdog = null; return; }
                    try { watched.wait(wait / 1_000_000L + 1); }
                    catch (InterruptedException e) { watchdog = null; return; }
                }
            }
            // Closing calls the owner, so never do it while holding the lock.
            for (Conn c : silent) { Diag.log("link", c.link.route() + " idle timeout"); c.link.abort(); c.close(); }
            silent.clear();
        }
    }

    // The encrypted file channel and control channel share the same WebRTC connection.
    void fileProgress() { if (link.invited()) lastIn = System.nanoTime(); }

    private final java.util.concurrent.LinkedBlockingQueue<Msg> queue = new java.util.concurrent.LinkedBlockingQueue<>();
    private static final Msg STOP = new Msg(""), CLOSE = new Msg("");
    private Thread writer;

    /** Queues a message; never blocks, safe on any thread. False if the link is gone. */
    public boolean send(Msg m) {
        if (closed) return false;
        synchronized (queue) {
            if (writer == null) {
                writer = new Thread(this::writeLoop, "huddle-send");
                writer.setDaemon(true);
                writer.start();
            }
        }
        queue.add(m);
        return true;
    }

    private volatile long lastVoice;
    private volatile boolean sending;

    boolean sendIdle(Msg piece) {
        if (sending || !queue.isEmpty() || Files.busy() || System.nanoTime() - lastVoice < 350_000_000L) return false;
        return send(piece);
    }

    void voice(int speaker, String name, String audio, boolean ends, long spoken) {
        lastVoice = System.nanoTime();
        // A phone that shares its radio between two channels sends in bursts every few hundred ms.
        // Keep that much speech; only drop it when the link is really stuck.
        if (queue.size() >= 50) return;
        Msg m = new Msg("voice").put("speaker", speaker).put("name", name).put("audio", audio);
        if (ends) m.put("ends", true);
        if (spoken >= 0) m.put("spoken", spoken);
        m.expiresNs = System.nanoTime() + 1_000_000_000L;
        send(m);
    }

    /** Sends a last message, then closes the link. */
    public void sendAndClose(Msg m) {
        if (!send(m)) return;
        queue.add(CLOSE);
    }

    /** Sends now on this thread (not the main thread). Used before raw file bytes. */
    boolean sendNow(Msg m) {
        if (closed) return false;
        try {
            synchronized (out) { m.write(out); out.flush(); }
            return true;
        } catch (IOException e) {
            close();
            return false;
        }
    }

    private void writeLoop() {
        try {
            while (!closed) {
                Msg m = queue.take();
                if (m == STOP) break;
                if (m == CLOSE) { synchronized (out) { out.flush(); } close(); break; }
                sending = true;
                synchronized (out) {
                    if (m.expiresNs == 0 || System.nanoTime() < m.expiresNs) m.write(out);
                    if (queue.isEmpty() || m.expiresNs != 0) out.flush();
                }
                sending = false;
            }
        } catch (InterruptedException | IOException e) {
            if (!closed) Diag.log("link", link.route() + " write stopped " + e.getClass().getSimpleName());
            close();
        }
    }

    public String remoteIp() { return link.peer(); }

    public boolean isClosed() { return closed; }

    public void close() {
        synchronized (watched) {
            if (closed) return;
            closed = true;
            if (watched.remove(this) && watched.isEmpty()) watched.notifyAll();
        }
        queue.add(STOP);
        link.close();
        Handler h = handler;
        if (h != null) h.onClosed(this);
    }
}
