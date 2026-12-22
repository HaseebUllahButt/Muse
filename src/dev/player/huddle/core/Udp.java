package dev.player.huddle.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Direct phone-to-phone links over any IP network, the internet included, on one UDP port.
 *
 * Two phones on different networks cannot simply call each other: home, campus and mobile routers block
 * calls from outside. But a router lets answers back in. So each phone learns its public address from a
 * public address service (STUN: a few bytes, no music), they swap addresses in private (over Bluetooth),
 * and both send to each other at the same time. Each router then sees the other phone's packets as
 * answers and lets them in ("hole punching"). After that, songs go straight from phone to phone.
 *
 * On top of the raw packets this class gives an ordered, reliable byte stream (a {@link Link}), so the
 * Huddle lock (Secure) and the file transfer run unchanged. Lost packets are sent again; the sending rate
 * grows while nothing is lost and halves on loss, like TCP.
 */
public final class Udp {
    public interface Accept { void on(Link l); }

    private static final byte MARK = 0x48;   // 'H'. STUN packets start with 0x00 or 0x01, so they never clash.
    private static final byte PUNCH = 1, PUNCH_OK = 2, SYN = 3, SYN_OK = 4, DATA = 5, ACK = 6, FIN = 7, RST = 8, KEEP = 9;
    static final int PAYLOAD = 1150;           // fits every path without splitting (IPv6 minimum MTU is 1280)
    private static final int MAX_WINDOW = 2048, MIN_WINDOW = 4, START_WINDOW = 32, RECV_LIMIT = 4096;
    private static final long IDLE_NS = 20_000_000_000L, KEEP_NS = 4_000_000_000L;

    private final DatagramSocket sock;
    private final SecureRandom rnd = new SecureRandom();
    private final ConcurrentHashMap<Long, Stream> streams = new ConcurrentHashMap<>();
    // Skipping a song cancels its stream on the Android UI thread. Only the
    // transport thread may send the reset, even after the stream is removed.
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> resets =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Addresses that proved they know the session secret: only they may open streams. */
    private final CopyOnWriteArraySet<InetSocketAddress> allowed = new CopyOnWriteArraySet<>();
    private final ConcurrentHashMap<InetSocketAddress, Long> lastHeard = new ConcurrentHashMap<>();
    private volatile byte[] secret;
    private volatile Accept accept;
    private volatile boolean closed;
    private final ConcurrentHashMap<String, InetSocketAddress> stunReplies = new ConcurrentHashMap<>();
    private volatile InetSocketAddress punched;
    private volatile Thread ticker;

    public Udp() throws SocketException { this(new DatagramSocket(null)); }

    Udp(DatagramSocket socket) throws SocketException {
        sock = socket;
        sock.setReuseAddress(true);
        sock.bind(new InetSocketAddress(0));
        sock.setReceiveBufferSize(2 * 1024 * 1024);
        sock.setSendBufferSize(1024 * 1024);
        Thread r = new Thread(this::readLoop, "huddle-udp-read");
        r.setDaemon(true);
        r.start();
        Thread t = new Thread(this::tickLoop, "huddle-udp-tick");
        t.setDaemon(true);
        ticker = t;
        t.start();
    }

    public int port() { return sock.getLocalPort(); }

    /** The session secret: only phones that know it can open streams here. */
    public void setSecret(byte[] s) { secret = s; }

    /** Streams opened by other phones arrive here (host side). */
    public void setAccept(Accept a) { accept = a; }

    public void close() {
        closed = true;
        for (Stream s : streams.values()) s.shut(false);
        sock.close();
        wakeTick();
    }

    // ---- Public address (STUN, RFC 5389 binding request) ----

    /**
     * This socket's address as seen from the internet, or null. Asks two services: if both see the same
     * port, the router keeps one public port per socket and hole punching will work.
     */
    public List<InetSocketAddress> publicAddresses(int timeoutMs) {
        List<InetSocketAddress> out = new ArrayList<>();
        publicAddresses(timeoutMs, out::add);
        return out;
    }

    public void publicAddresses(int timeoutMs, java.util.function.Consumer<InetSocketAddress> found) {
        String[][] servers = { { "stun.l.google.com", "19302" }, { "stun.cloudflare.com", "3478" } };
        java.util.Set<InetSocketAddress> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.List<Thread> checks = new ArrayList<>();
        for (String[] server : servers) {
            Thread check = new Thread(() -> {
                try {
                    InetAddress[] ips = InetAddress.getAllByName(server[0]);
                    // Try IPv4 first on mobile networks with incomplete IPv6 support.
                    java.util.Arrays.sort(ips, java.util.Comparator.comparingInt(ip -> ip.getAddress().length));
                    for (InetAddress ip : ips) {
                        if (closed) return;
                        InetSocketAddress a = stun(ip, Integer.parseInt(server[1]), timeoutMs);
                        if (a != null && seen.add(a)) synchronized (found) { found.accept(a); }
                    }
                } catch (Exception e) { lastStunError = server[0] + ": " + e; }
            }, "huddle-address");
            checks.add(check);
            check.start();
        }
        for (Thread check : checks) {
            try { check.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private InetSocketAddress stun(InetAddress ip, int port, int timeoutMs) {
        String host = ip.getHostAddress();
        try {
            byte[] tid = new byte[12];
            rnd.nextBytes(tid);
            ByteBuffer b = ByteBuffer.allocate(20);
            b.putShort((short) 1).putShort((short) 0).putInt(0x2112A442).put(tid);
            String key = hex(tid);
            long end = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < end) {
                sock.send(new DatagramPacket(b.array(), 20, new InetSocketAddress(ip, port)));
                for (int i = 0; i < 10; i++) {
                    InetSocketAddress got = stunReplies.remove(key);
                    if (got != null) return got;
                    Thread.sleep(30);
                }
            }
        } catch (Exception e) { lastStunError = host + ": " + e; }
        return null;
    }

    /** Why the last address check failed, for the log. */
    public volatile String lastStunError = "";

    private void onStun(byte[] d, int n) {
        if (n < 20) return;
        ByteBuffer b = ByteBuffer.wrap(d, 0, n);
        if (b.getShort(0) != 0x0101 || b.getInt(4) != 0x2112A442) return;
        String key = hex(java.util.Arrays.copyOfRange(d, 8, 20));
        int i = 20;
        while (i + 4 <= n) {
            int t = b.getShort(i) & 0xffff, l = b.getShort(i + 2) & 0xffff;
            if (t == 0x20 && l >= 8) {                           // XOR-MAPPED-ADDRESS
                int p = (b.getShort(i + 6) & 0xffff) ^ 0x2112;
                int len = d[i + 5] == 1 ? 4 : d[i + 5] == 2 ? 16 : 0;
                if (len == 0 || l < 4 + len) return;
                byte[] ip = new byte[len];
                for (int k = 0; k < len; k++) ip[k] = (byte) (d[i + 8 + k] ^ d[4 + k]);   // cookie, then transaction id
                try { stunReplies.put(key, new InetSocketAddress(InetAddress.getByAddress(ip), p)); } catch (Exception ignored) { }
                return;
            }
            i += 4 + l + ((4 - l % 4) % 4);
        }
    }

    // ---- Hole punching ----

    /**
     * Sends to every address the other phone gave us until one answers. The other phone does the same at
     * the same time. Returns the address that works, or null after the time limit.
     */
    public InetSocketAddress punch(List<InetSocketAddress> theirs, int timeoutMs) throws InterruptedException {
        punched = null;
        long end = System.currentTimeMillis() + timeoutMs;
        byte[] p = packet(PUNCH, 0, 0, secret, 0, secret.length);
        while (System.currentTimeMillis() < end && !closed) {
            for (InetSocketAddress a : theirs) send(p, p.length, a);
            InetSocketAddress ok = punched;
            if (ok != null && theirs.contains(ok)) return ok;
            Thread.sleep(80);
        }
        return null;
    }

    // ---- Streams ----

    /** Opens a stream to a phone we punched through to. */
    public Link connect(InetSocketAddress to, int timeoutMs) throws IOException {
        long id = rnd.nextLong();
        Stream s = new Stream(id, to);
        streams.put(id, s);
        wakeTick();
        allowed.add(to);
        long end = System.currentTimeMillis() + timeoutMs;
        byte[] p = packet(SYN, id, 0, secret, 0, secret.length);
        try {
            while (!s.open && !s.dead && System.currentTimeMillis() < end && !closed) {
                send(p, p.length, to);
                synchronized (s) { if (!s.open && !s.dead) s.wait(150); }
            }
        } catch (InterruptedException e) { throw new InterruptedIOException(); }
        if (!s.open) { streams.remove(id); throw new IOException("no answer from " + to); }
        return s;
    }

    /** Dialer for file transfers: a new stream each time, through the same opened path. */
    public Link.Dialer dialer(InetSocketAddress to) { return () -> connect(to, 5000); }

    private byte[] packet(byte type, long id, int seq, byte[] data, int off, int len) {
        byte[] p = new byte[14 + len];
        ByteBuffer b = ByteBuffer.wrap(p);
        b.put(MARK).put(type).putLong(id).putInt(seq);
        if (len > 0) System.arraycopy(data, off, p, 14, len);
        return p;
    }

    /** Tests only: share of packets to drop on purpose. */
    static volatile double testDrop;

    private void send(byte[] p, int n, InetSocketAddress to) {
        if (testDrop > 0 && rnd.nextDouble() < testDrop) return;
        try { sock.send(new DatagramPacket(p, n, to)); } catch (IOException ignored) { }
    }

    private boolean secretOk(byte[] d, int off, int n) {
        byte[] s = secret;
        if (s == null || n - off != s.length) return false;
        int diff = 0;
        for (int i = 0; i < s.length; i++) diff |= d[off + i] ^ s[i];
        return diff == 0;
    }

    private void readLoop() {
        byte[] d = new byte[2048];
        DatagramPacket dp = new DatagramPacket(d, d.length);
        while (!closed) {
            try {
                dp.setLength(d.length);
                sock.receive(dp);
            } catch (IOException e) { if (closed) return; continue; }
            int n = dp.getLength();
            InetSocketAddress from = (InetSocketAddress) dp.getSocketAddress();
            if (n > 0 && d[0] != MARK) { onStun(d, n); continue; }
            if (n < 14) continue;
            ByteBuffer b = ByteBuffer.wrap(d, 0, n);
            byte type = d[1];
            long id = b.getLong(2);
            int seq = b.getInt(10);
            lastHeard.put(from, System.nanoTime());
            switch (type) {
                case PUNCH:
                    if (!secretOk(d, 14, n)) break;
                    allowed.add(from);
                    byte[] ok = packet(PUNCH_OK, 0, 0, secret, 0, secret.length);
                    send(ok, ok.length, from);
                    punched = from;
                    break;
                case PUNCH_OK:
                    if (!secretOk(d, 14, n)) break;
                    allowed.add(from);
                    punched = from;
                    break;
                case SYN: {
                    if (!secretOk(d, 14, n) || !allowed.contains(from)) break;
                    Stream s = streams.get(id);
                    if (s == null) {
                        s = new Stream(id, from);
                        s.open = true;
                        streams.put(id, s);
                        wakeTick();
                        Accept a = accept;
                        if (a != null) { Stream fs = s; new Thread(() -> a.on(fs), "huddle-udp-accept").start(); }
                        else { streams.remove(id); break; }
                    }
                    byte[] p = packet(SYN_OK, id, 0, null, 0, 0);
                    send(p, p.length, from);
                    break;
                }
                case SYN_OK: {
                    Stream s = streams.get(id);
                    if (s != null && s.peer.equals(from)) { s.open = true; synchronized (s) { s.notifyAll(); } }
                    break;
                }
                case DATA: { Stream s = streams.get(id); if (s != null && s.peer.equals(from)) s.onData(seq, d, 14, n - 14); break; }
                case ACK: { Stream s = streams.get(id); if (s != null && s.peer.equals(from)) s.onAck(seq, n >= 22 ? b.getLong(14) : 0); break; }
                case FIN: { Stream s = streams.get(id); if (s != null && s.peer.equals(from)) s.onFin(seq); break; }
                case RST: { Stream s = streams.get(id); if (s != null && s.peer.equals(from)) s.shut(false); break; }
                default: break;
            }
        }
    }

    /** New data, a closing stream or a reset needs the timer now, not after its idle nap. */
    private void wakeTick() {
        Thread t = ticker;
        if (t != null) java.util.concurrent.locks.LockSupport.unpark(t);
    }

    private boolean busy() {
        for (Stream s : streams.values()) if (s.busy()) return true;
        return false;
    }

    private void tickLoop() {
        long lastKeep = 0;
        while (!closed) {
            // Nothing on its way: nap about 1 s instead of waking 100 times a second. New data ends
            // the nap. Keep-alives still go every 4 s.
            if (resets.isEmpty() && !busy()) {
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000_000L);
                if (Thread.interrupted()) return;
            }
            if (busy()) {
                try { Thread.sleep(10); } catch (InterruptedException e) { return; }
            }
            Runnable reset;
            while ((reset = resets.poll()) != null) reset.run();
            long now = System.nanoTime();
            for (Stream s : streams.values()) s.tick(now);
            if (now - lastKeep > KEEP_NS) {             // routers forget quiet paths after 30 s or so
                lastKeep = now;
                byte[] k = packet(KEEP, 0, 0, null, 0, 0);
                for (InetSocketAddress a : allowed) {
                    Long h = lastHeard.get(a);
                    if (h != null && now - h < 120_000_000_000L) send(k, k.length, a);
                }
            }
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ---- One reliable stream ----

    private final class Stream implements Link {
        final long id;
        final InetSocketAddress peer;
        volatile boolean open, dead;

        // sending
        private int nextSeq;                                   // next new packet number
        private final TreeMap<Integer, Seg> flight = new TreeMap<>();
        private double cwnd = START_WINDOW, ssthresh = MAX_WINDOW;
        private long srtt = 100_000_000L, rttvar = 50_000_000L; // ns
        private int finSeq = -1;
        private boolean finAcked;
        private long closeBy;
        private long lastIn = System.nanoTime(), lastLossAt, lastPulse = lastIn;

        // receiving
        private int expect;                                    // next packet number to hand over
        private final TreeMap<Integer, byte[]> early = new TreeMap<>();
        private final LinkedBlockingQueue<byte[]> ready = new LinkedBlockingQueue<>();
        private int theirFin = -1;
        private volatile boolean eof;
        private static final int ACK_EVERY = 2;
        private int unacked;

        Stream(long id, InetSocketAddress peer) { this.id = id; this.peer = peer; }

        final class Seg { final byte[] p; long sentAt; int tries; boolean lost; Seg(byte[] p) { this.p = p; } }

        // -- sending side --

        synchronized void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                if (dead || closeBy != 0) throw new IOException("link closed");
                while (flight.size() >= (int) cwnd && !dead && closeBy == 0) {
                    try { wait(50); } catch (InterruptedException e) { throw new InterruptedIOException(); }
                }
                if (dead || closeBy != 0) throw new IOException("link closed");
                int n = Math.min(PAYLOAD, len);
                Seg s = new Seg(packet(DATA, id, nextSeq, b, off, n));
                boolean first = flight.isEmpty();
                flight.put(nextSeq++, s);
                s.sentAt = System.nanoTime();
                if (first) wakeTick();
                send(s.p, s.p.length, peer);
                off += n;
                len -= n;
            }
        }

        synchronized void sendFin() {
            if (finSeq >= 0 || dead) return;
            finSeq = nextSeq++;
            Seg s = new Seg(packet(FIN, id, finSeq, null, 0, 0));
            flight.put(finSeq, s);
            s.sentAt = System.nanoTime();
            wakeTick();
            send(s.p, s.p.length, peer);
        }

        synchronized void onAck(int cum, long sack) {
            lastIn = System.nanoTime();
            long now = lastIn;
            int newly = 0;
            Iterator<Map.Entry<Integer, Seg>> it = flight.entrySet().iterator();
            int highest = -1;
            while (it.hasNext()) {
                Map.Entry<Integer, Seg> e = it.next();
                int q = e.getKey();
                boolean got = q < cum || (q > cum && q - cum - 1 < 64 && ((sack >>> (q - cum - 1)) & 1) == 1);
                if (got) {
                    Seg s = e.getValue();
                    if (s.tries == 0) {                         // only clean samples teach the round trip
                        long r = now - s.sentAt;
                        rttvar = (3 * rttvar + Math.abs(srtt - r)) / 4;
                        srtt = (7 * srtt + r) / 8;
                    }
                    if (q == finSeq) finAcked = true;
                    it.remove();
                    newly++;
                    highest = Math.max(highest, q);
                }
            }
            if (newly > 0) {
                if (cwnd < ssthresh) cwnd = Math.min(MAX_WINDOW, cwnd + newly);
                else cwnd = Math.min(MAX_WINDOW, cwnd + (double) newly / cwnd);
            }
            // Packets well below one that arrived, and older than a round trip, are lost: send again now.
            if (highest >= 0) {
                for (Map.Entry<Integer, Seg> e : flight.entrySet()) {
                    if (e.getKey() >= highest - 3) break;
                    Seg s = e.getValue();
                    if (!s.lost && now - s.sentAt > srtt) { s.lost = true; resend(s, now); loss(now); }
                }
            }
            notifyAll();
        }

        private void resend(Seg s, long now) {
            s.tries++;
            s.sentAt = now;
            s.lost = false;
            send(s.p, s.p.length, peer);
        }

        private void loss(long now) {
            if (now - lastLossAt < srtt) return;                // one cut per round trip
            lastLossAt = now;
            ssthresh = Math.max(MIN_WINDOW, cwnd / 2);
            cwnd = ssthresh;
        }

        /** True while packets wait for an answer, or an answer or a close waits to go out. */
        synchronized boolean busy() { return !dead && (!flight.isEmpty() || unacked > 0 || closeBy != 0); }

        synchronized void tick(long now) {
            if (dead) return;
            if (closeBy != 0) {
                if (now >= closeBy || (finAcked && flight.isEmpty())) { shut(true); return; }
                sendFin();
            }
            if (now - lastIn > IDLE_NS && open) { shut(true); return; }
            long rto = Math.max(150_000_000L, Math.min(2_000_000_000L, srtt + 4 * rttvar));
            boolean timedOut = false;
            for (Seg s : flight.values()) {
                // A short control message can be the only packet in flight.
                // Retry once quickly instead of waiting for a bulk data timeout.
                if (s.tries == 0 && s.p.length < PAYLOAD && flight.size() <= 3
                        && now - s.sentAt > 65_000_000L) {
                    resend(s, now);
                    continue;
                }
                if (now - s.sentAt > rto) {
                    if (s.tries > 30) { shut(true); return; }
                    resend(s, now);
                    timedOut = true;
                }
            }
            // A burst of lost packets is one congestion event.
            if (timedOut) loss(now);
            // Long Opus conversions can leave both ends waiting longer than IDLE_NS.
            // Repeat the current acknowledgement so the peer knows this stream is alive.
            if (unacked > 0 || (open && finSeq < 0 && now - lastPulse >= KEEP_NS)) sendAck();
        }

        // -- receiving side --

        void onData(int seq, byte[] d, int off, int n) {
            synchronized (this) {
                lastIn = System.nanoTime();
                if (seq >= expect && seq - expect < RECV_LIMIT && !early.containsKey(seq)) {
                    byte[] c = new byte[n];
                    System.arraycopy(d, off, c, 0, n);
                    early.put(seq, c);
                    deliver();
                }
                if (++unacked >= ACK_EVERY || seq != expect - 1) sendAck();
                else wakeTick();
            }
        }

        void onFin(int seq) {
            synchronized (this) {
                lastIn = System.nanoTime();
                theirFin = seq;
                if (seq >= expect) early.put(seq, null);
                deliver();
                sendAck();
            }
        }

        private void deliver() {
            while (!early.isEmpty() && early.firstKey() == expect) {
                byte[] c = early.remove(expect);
                expect++;
                if (c == null) { eof = true; ready.add(new byte[0]); }
                else ready.add(c);
            }
        }

        private void sendAck() {
            lastPulse = System.nanoTime();
            unacked = 0;
            long sack = 0;
            for (int q : early.keySet()) {
                int k = q - expect - 1;
                if (k >= 0 && k < 64) sack |= 1L << k;
            }
            byte[] p = new byte[22];
            ByteBuffer b = ByteBuffer.wrap(p);
            b.put(MARK).put(ACK).putLong(id).putInt(expect).putLong(sack);
            send(p, p.length, peer);
        }

        void shut(boolean tell) {
            synchronized (this) {
                if (dead) return;
                dead = true;
                notifyAll();
            }
            ready.add(new byte[0]);
            streams.remove(id, this);
            if (tell && !closed) {
                byte[] p = packet(RST, id, 0, null, 0, 0);
                InetSocketAddress target = peer;
                resets.add(() -> send(p, p.length, target));
                wakeTick();
            }
        }

        // -- Link --

        private final InputStream in = new InputStream() {
            private byte[] cur;
            private int pos;
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 0xff;
            }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                while (cur == null || pos >= cur.length) {
                    if (cur != null && cur.length == 0) { ready.add(cur); return -1; }  // keep the end mark
                    try {
                        cur = ready.take(); // Every close path adds an empty packet.
                    } catch (InterruptedException e) { throw new InterruptedIOException(); }
                    pos = 0;
                }
                if (cur.length == 0) { ready.add(cur); return -1; }
                int n = Math.min(len, cur.length - pos);
                System.arraycopy(cur, pos, b, off, n);
                pos += n;
                return n;
            }
            @Override public int available() { return cur == null ? 0 : cur.length - pos; }
        };

        private final OutputStream out = new OutputStream() {
            @Override public void write(int b) throws IOException { write(new byte[] { (byte) b }, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException { Stream.this.write(b, off, len); }
        };

        @Override public InputStream input() { return in; }
        @Override public OutputStream output() { return out; }
        @Override public boolean internet() { return true; }
        @Override public void abort() { shut(true); }
        @Override public void endOutput() { sendFin(); }
        @Override public String peer() { return peer.getAddress().getHostAddress(); }

        @Override public synchronized void close() {
            // Let the transport thread drain queued data without blocking the caller.
            if (dead || closeBy != 0) return;
            closeBy = System.nanoTime() + 2_000_000_000L;
            wakeTick();
            ready.add(new byte[0]);
            notifyAll();
        }
    }
}
