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
        private volatile boolean cancelled;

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
                outcome = "done";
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
        final AtomicLong lastByte = new AtomicLong();
        Thread watch = null;
        try {
            l = upload == null ? dialer.dial() : upload.link;
            route = l.route();
            Diag.log("transfer", "receive start " + route);
            // Either phone may be encoding. Give it time before the first byte only.
            boolean audio = OpusFile.audio(what);
            lastByte.set(System.nanoTime() + (audio ? (OpusFile.PREPARE_MS - 30_000L) * 1_000_000L : 0));
            // Watchdog: a link with no new bytes for 30 s is cut, so a retry can start (Bluetooth has no read timeout).
            final Link wl = l;
            watch = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    if (System.nanoTime() - lastByte.get() > 30_000_000_000L) { wl.close(); return; }
                }
            }, "huddle-fetch-watch");
            watch.setDaemon(true);
            watch.start();
            if (l instanceof Link.Tcp) ((Link.Tcp) l).socket.setSoTimeout(audio ? OpusFile.PREPARE_MS : 15000);
            Conn c = upload == null ? new Conn(l, false) : upload;
            if (cancelled.getAsBoolean() || update && (!nearby(c) || busy())) return false;
            if (upload == null) c.sendNow(new Msg("get").put("chunks", audio).put("key", key).put("what", what).put("tok", token));
            Msg head = c.readOne();
            boolean chunks = audio && "chunks".equals(head.type);
            if (!chunks && !"file".equals(head.type)) { outcome = "missing"; return false; }
            if (!chunks) {
                lastByte.set(System.nanoTime());
                if (l instanceof Link.Tcp) ((Link.Tcp) l).socket.setSoTimeout(15000);
            }
            long size = head.lng(chunks ? "estimate" : "size"), lastTell = 0;
            if (update && (size <= 0 || size > MAX_UPDATE || dest.getParentFile().getUsableSpace() < size * 2)) return false;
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
                        if (n < 0 || n > BLOCK) return false;
                        in.readFully(buf, 0, n);
                    } else {
                        n = in.read(buf, 0, (int) Math.min(buf.length, size - done));
                        if (n < 0) throw new java.io.EOFException("Incomplete song");
                    }
                    out.write(buf, 0, n);
                    done += n;
                    lastByte.set(System.nanoTime());
                    if (p != null && done - lastTell >= (l.slow() ? 8192 : Math.max(65536, size / 100))) {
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
