package dev.player.huddle.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicLong;

/** Sends and fetches song files over a separate link, so big files never delay control messages. */
public final class Files {
    public interface Source { File find(String key, String what); }
    public interface Progress { void on(long done, long total); }

    private Files() { }

    /** Answers one "get" request. Only songs in the session are ever sent. */
    static void serve(Conn c, Msg get, Source src) {
        try {
            File f = src == null ? null : src.find(get.str("key"), get.str("what"));
            if (f == null || !f.isFile() || (OpusFile.audio(get.str("what")) && !OpusFile.hasHeader(f))) { c.sendNow(new Msg("nofile")); return; }
            long size = f.length();
            c.sendNow(new Msg("file").put("size", size));
            if (c.link.slow()) System.err.println("huddle serve: head sent, " + size + " bytes to go");
            OutputStream out = c.output();
            byte[] buf = new byte[64 * 1024];
            long sent = 0, told = 0;
            try (InputStream in = new FileInputStream(f)) {
                int n;
                while ((n = in.read(buf, 0, c.link.slow() ? 8192 : buf.length)) > 0) {
                    out.write(buf, 0, n);
                    if (c.link.slow()) out.flush();
                    sent += n;
                    if (c.link.slow() && sent - told >= 512 * 1024) { System.err.println("huddle serve: " + sent / 1024 + " KB written"); told = sent; }
                }
            }
            out.flush();
            c.link.endOutput();
            c.input().read();                   // wait for the other side to close
        } catch (IOException e) {
            System.err.println("huddle serve: " + e);
        } finally {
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
        File part = new File(dest.getPath() + "." + Thread.currentThread().getId() + ".part");
        Link l = null;
        final AtomicLong lastByte = new AtomicLong();
        Thread watch = null;
        try {
            l = upload == null ? dialer.dial() : upload.link;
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
            if (upload == null) c.sendNow(new Msg("get").put("key", key).put("what", what).put("tok", token));
            Msg head = c.readOne();
            if (l.slow()) System.err.println("huddle fetch: head " + head);
            if (!"file".equals(head.type)) return false;
            lastByte.set(System.nanoTime());
            if (l instanceof Link.Tcp) ((Link.Tcp) l).socket.setSoTimeout(15000);
            long size = head.lng("size"), done = 0, lastTell = 0;
            InputStream in = c.input();
            byte[] buf = new byte[64 * 1024];
            try (OutputStream out = new FileOutputStream(part)) {
                int n;
                while (done < size && (n = in.read(buf, 0, (int) Math.min(buf.length, size - done))) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    lastByte.set(System.nanoTime());
                    if (p != null && done - lastTell >= (l.slow() ? 8192 : Math.max(65536, size / 100))) { p.on(done, size); lastTell = done; }
                }
            }
            if (done != size || (audio && !OpusFile.hasHeader(part))) return false;
            if (!part.renameTo(dest)) return false;
            if (p != null) p.on(size, size);
            return true;
        } catch (IOException e) {
            System.err.println("huddle fetch: " + e);
            return false;
        } finally {
            if (watch != null) watch.interrupt();
            if (l != null) l.close();
            part.delete();
        }
    }
}
