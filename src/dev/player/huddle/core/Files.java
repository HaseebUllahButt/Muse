package dev.player.huddle.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** Sends and fetches song files over a separate link, so big files never delay control messages. */
public final class Files {
    public interface Source { File find(String key, String what); }
    public interface Progress { void on(long done, long total); }

    private Files() { }

    /** Answers one "get" request. Only songs in the session are ever sent. */
    static void serve(Conn c, Msg get, Source src) {
        try {
            File f = src == null ? null : src.find(get.str("key"), get.str("what"));
            if (f == null || !f.isFile()) { c.sendNow(new Msg("nofile")); return; }
            long size = f.length();
            c.sendNow(new Msg("file").put("size", size));
            OutputStream out = c.output();
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = new FileInputStream(f)) {
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            out.flush();
            c.socket.shutdownOutput();
            c.socket.getInputStream().read();   // wait for the other side to close
        } catch (IOException e) {
            System.err.println("huddle serve: " + e);
        } finally {
            c.close();
        }
    }

    /** Downloads key/what from host:port into dest (through a .part file). False if missing or failed. */
    public static boolean fetch(String host, int port, String token, String key, String what, File dest, Progress p) {
        File part = new File(dest.getPath() + ".part");
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setSoTimeout(15000);
            s.setReceiveBufferSize(512 * 1024);
            Conn c = new Conn(s, false);
            c.sendNow(new Msg("get").put("key", key).put("what", what).put("tok", token));
            Msg head = c.readOne();
            if (!"file".equals(head.type)) return false;
            long size = head.lng("size"), done = 0, lastTell = 0;
            InputStream in = c.input();
            byte[] buf = new byte[64 * 1024];
            try (OutputStream out = new FileOutputStream(part)) {
                int n;
                while (done < size && (n = in.read(buf, 0, (int) Math.min(buf.length, size - done))) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (p != null && done - lastTell > 256 * 1024) { p.on(done, size); lastTell = done; }
                }
            }
            if (done != size) return false;
            if (p != null) p.on(size, size);
            return part.renameTo(dest);
        } catch (IOException e) {
            System.err.println("huddle fetch: " + e);
            return false;
        } finally {
            part.delete();
        }
    }
}
