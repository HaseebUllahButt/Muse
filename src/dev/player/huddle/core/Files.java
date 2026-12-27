package dev.player.huddle.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Sends and fetches song files over a separate link, so big files never delay control messages. */
public final class Files {
    public interface Source { File find(String key, String what); }
    /** A cache miss can send the new encoding while it is being written. */
    public interface StreamingSource extends Source {
        File find(String key, String what, Stream stream);
        @Override default File find(String key, String what) { return find(key, what, null); }
    }
    public interface Progress { void on(long done, long total); }

    private Files() { }
    private static final java.util.concurrent.atomic.AtomicInteger active = new java.util.concurrent.atomic.AtomicInteger();
    public static boolean busy() { return active.get() != 0; }

    public static final String UPDATE = "muse-apk";
    public static final long MAX_UPDATE = 128L << 20;
    private static final java.util.concurrent.Semaphore uploads = new java.util.concurrent.Semaphore(1);

    public static boolean nearby(Conn c) {
        return c != null && !c.isClosed() && !c.link.slow() && !c.link.internet() && !c.link.invited();
    }

    private static final int BLOCK = 32768;

    /** Read from the encoder's open file, not a second copy in memory.
     * The descriptor survives the final rename. Never commit a cancelled encoding. */
    public static final class Stream {
        private final Conn conn;
        private final CountDownLatch finished = new CountDownLatch(1);
        private FutureTask<Void> sender;
        private long size = -1;
        private volatile long sent;
        private volatile boolean cancelled, unusable;

        private Stream(Conn conn) { this.conn = conn; }

        /** Called after truncation, before the first encoder write. */
        public void start(File part, long estimate, BooleanSupplier cancelled) {
            FileInputStream in;
            try { in = new FileInputStream(part); }
            catch (IOException unavailable) { return; } // fall back to the finished file
            sender = new FutureTask<>(() -> {
                try (in) {
                    if (!conn.sendNow(new Msg("chunks").put("estimate", estimate))) throw new IOException("Link closed");
                    DataOutputStream out = new DataOutputStream(conn.output());
                    byte[] buf = new byte[conn.link.slow() ? 8192 : BLOCK];
                    while (!cancelled.getAsBoolean()) {
                        boolean done = finished.getCount() == 0;
                        int n = in.read(buf);
                        if (n > 0) {
                            out.writeInt(n);
                            out.write(buf, 0, n);
                            out.flush();
                            sent += n;
                        } else if (done && size < 0) {
                            // The song failed, not the link. Say so, or the listener changes networks.
                            unusable = true;
                            out.writeInt(-1);
                            out.flush();
                            return null;
                        } else if (done) {
                            if (sent != size || sent == 0) throw new IOException("Incomplete encoding");
                            out.writeInt(0);
                            out.writeLong(sent);
                            out.flush();
                            return null;
                        } else finished.await(20, TimeUnit.MILLISECONDS);
                    }
                    this.cancelled = true;
                    throw new IOException("Song cancelled");
                } catch (Exception e) {
                    conn.close();
                    throw e;
                }
            });
            Thread worker = new Thread(sender, "huddle-send-opus");
            worker.setDaemon(true);
            worker.start();
        }

        private void finish(File file) throws IOException {
            if (OpusFile.hasHeader(file)) size = file.length();
            finished.countDown();
            try { sender.get(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            catch (ExecutionException e) { throw new IOException(e.getCause()); }
        }
    }

    /** Only approved local links can carry an app update. Songs always take priority. */
    static void serve(Conn c, Msg get, Source src) {
        boolean update = UPDATE.equals(get.str("what"));
        if (update && (!nearby(c) || busy() || !uploads.tryAcquire())) { c.close(); return; }
        try { serveFile(c, get, src, update); }
        finally { if (update) uploads.release(); }
    }

    private static void serveFile(Conn c, Msg get, Source src, boolean update) {
        long start = System.nanoTime(), sent = 0;
        String outcome = "missing";
        String route = c.link.route();
        Diag.log("transfer", "send start " + route);
        if (!update) active.incrementAndGet();
        Stream stream = get.bool("chunks") && OpusFile.audio(get.str("what")) && src instanceof StreamingSource
                ? new Stream(c) : null;
        try {
            File f = stream != null ? ((StreamingSource) src).find(get.str("key"), get.str("what"), stream)
                    : src == null ? null : src.find(get.str("key"), get.str("what"));
            if (stream != null && stream.sender != null) {
                stream.finish(f);
                c.link.endOutput();
                outcome = stream.unusable ? "failed conversion" : "done";
                c.input().read();
                return;
            }
            if (f == null || !f.isFile() || (OpusFile.audio(get.str("what")) && !OpusFile.hasHeader(f))) { c.sendNow(new Msg("nofile")); return; }
            long size = f.length();
            c.sendNow(new Msg("file").put("size", size));
            OutputStream out = c.output();
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = new FileInputStream(f)) {
                int n;
                while ((n = in.read(buf, 0, c.link.slow() ? 8192 : buf.length)) > 0) {
                    if (update && busy()) return;
                    out.write(buf, 0, n);
                    if (c.link.slow()) out.flush();
                    sent += n;
                }
            }
            out.flush();
            c.link.endOutput();
            outcome = "done";
            c.input().read();                   // wait for the other side to close
        } catch (IOException e) {
            outcome = "failed " + e.getClass().getSimpleName();
        } finally {
            if (!update) active.decrementAndGet();
            if (stream != null) stream.finished.countDown();
            if (stream != null && stream.sender != null) {
                sent = stream.sent;
                if (stream.cancelled) outcome = "cancelled";
            }
            Diag.log("transfer", "send " + outcome + " " + route + " bytes=" + sent
                    + " ms=" + (System.nanoTime() - start) / 1_000_000);
            c.close();
        }
    }

    /** Downloads key/what from host:port into dest (through a .part file). False if missing or failed. */
    public static boolean fetch(String host, int port, String token, String key, String what, File dest, Progress p) {
        return fetch(Link.Tcp.to(host, port, 5000), token, key, what, dest, p);
    }

    /** Same, over any kind of link. */
    public static boolean fetch(Link.Dialer dialer, String token, String key, String what, File dest, Progress p) {
        return receive(null, dialer, token, key, what, dest, p);
    }

    static boolean receive(Conn upload, Link.Dialer dialer, String token, String key, String what, File dest, Progress p) {
        return receive(upload, dialer, token, key, what, dest, p, () -> false);
    }

    static boolean receive(Conn upload, Link.Dialer dialer, String token, String key, String what,
                           File dest, Progress p, BooleanSupplier cancelled) {
        try {
            return receiveOnce(upload, dialer, token, key, what, dest, p, cancelled);
        } catch (IOException e) {
            System.err.println("huddle fetch: " + e);
            return false;
        }
    }

    static boolean receiveOnce(Conn upload, Link.Dialer dialer, String token, String key, String what,
                               File dest, Progress p, BooleanSupplier cancelled) throws IOException {
        boolean update = UPDATE.equals(what);
        if (!update) active.incrementAndGet();
        File part = new File(dest.getPath() + "." + Thread.currentThread().getId() + ".part");
        Link l = null;
        long start = System.nanoTime(), done = 0;
        String route = "dial", outcome = "failed";
        final AtomicLong deadline = new AtomicLong();
        Thread watch = null;
        try {
            l = upload == null ? dialer.dial() : upload.link;
            route = l.route();
            Diag.log("transfer", "receive start " + route);
            // A stuck handshake cannot be a slow encoder. Match the TCP server's opening limit.
            boolean audio = OpusFile.audio(what);
            int stallMs = l.slow() ? 30_000 : audio ? 10_000 : 15_000;
            long stallNs = TimeUnit.MILLISECONDS.toNanos(stallMs);
            deadline.set(System.nanoTime() + stallNs);
            final Link wl = l;
            watch = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    if (System.nanoTime() - deadline.get() >= 0) {
                        Diag.log("transfer", "stalled " + wl.route());
                        wl.abort();
                        return;
                    }
                }
            }, "huddle-fetch-watch");
            watch.setDaemon(true);
            watch.start();
            if (l instanceof Link.Tcp tcp) tcp.socket.setSoTimeout(stallMs);
            Conn c = upload == null ? new Conn(l, false) : upload;
            if (cancelled.getAsBoolean() || update && (!nearby(c) || busy())) return false;
            if (upload == null && !c.sendNow(new Msg("get").put("chunks", audio)
                    .put("key", key).put("what", what).put("tok", token))) throw new IOException("Link closed");
            // Older senders prepare the entire song before replying. Streaming senders can
            // also pause between the chunks header and the first encoded bytes.
            if (audio) {
                deadline.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OpusFile.PREPARE_MS));
                if (l instanceof Link.Tcp tcp) tcp.socket.setSoTimeout(OpusFile.PREPARE_MS);
            }
            Msg head = c.readOne();
            boolean chunks = audio && "chunks".equals(head.type);
            if (!chunks && !"file".equals(head.type)) { outcome = "missing"; return false; }
            if (chunks) {
                // The encoder can pause even after it starts writing.
                stallNs = TimeUnit.SECONDS.toNanos(30);
            } else {
                deadline.set(System.nanoTime() + stallNs);
                if (l instanceof Link.Tcp tcp) tcp.socket.setSoTimeout(stallMs);
            }
            long size = head.lng(chunks ? "estimate" : "size"), lastTell = 0;
            if (update && (size <= 0 || size > MAX_UPDATE || dest.getParentFile().getUsableSpace() < size * 2)) return false;
            long reportBytes = l.slow() ? 8192 : Math.max(65536, size / 100);
            long lastReport = System.nanoTime();
            if (("cover".equals(what) || "lyrics".equals(what) || "lrc".equals(what))
                    && (size <= 0 || size > (1 << 20))) return false;
            DataInputStream in = new DataInputStream(c.input());
            byte[] buf = new byte[64 * 1024];
            try (OutputStream out = new FileOutputStream(part)) {
                while (chunks || done < size) {
                    if (cancelled.getAsBoolean() || update && busy()) return false;
                    int n;
                    if (chunks) {
                        n = in.readInt();
                        if (n == 0) { size = in.readLong(); break; }
                        if (n == -1) outcome = "failed, no copy from the other phone";
                        if (n < 0 || n > BLOCK) return false;
                        in.readFully(buf, 0, n);
                    } else {
                        n = in.read(buf, 0, (int) Math.min(buf.length, size - done));
                        if (n < 0) throw new java.io.EOFException("Incomplete song");
                    }
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.nanoTime();
                    deadline.set(now + stallNs);
                    // Large songs can take many seconds per percent on a weak path.
                    if (p != null && (chunks || done < size) && ((audio && lastTell == 0)
                            || done - lastTell >= reportBytes || now - lastReport >= 1_000_000_000L)) {
                        lastReport = now;
                        p.on(done, chunks ? Math.max(done + 1, size) : size);
                        lastTell = done;
                    }
                }
            }
            if (done != size || (audio && !OpusFile.hasHeader(part))) return false;
            if (cancelled.getAsBoolean() || !part.renameTo(dest)) return false;
            if (p != null) p.on(size, size);
            outcome = "done";
            return true;
        } catch (IOException e) {
            outcome = "failed " + e.getClass().getSimpleName();
            throw e;
        } finally {
            if (!"done".equals(outcome) && cancelled.getAsBoolean()) outcome = "cancelled";
            Diag.log("transfer", "receive " + outcome + " " + route + " bytes=" + done
                    + " ms=" + (System.nanoTime() - start) / 1_000_000);
            if (!update) active.decrementAndGet();
            if (watch != null) watch.interrupt();
            if (l != null) l.close();
            part.delete();
        }
    }
}
