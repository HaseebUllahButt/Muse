package dev.player.huddle.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Listens for other phones. A link starts with "get" (file) or "hello" (control). */
public final class Server {
    public interface Control {
        void onHello(Conn c, Msg hello);
        default boolean visible(String rid) { return false; }
        default void onUpgrade(Conn c, Msg upgrade) { c.close(); }
        default void onUpload(Conn c, Msg upload) { c.close(); }
    }
    /** Says if a pass may get files. */
    public interface Gate { boolean allows(String token); }

    /** Preferred port; any free port is used if it is taken. */
    public static final int PORT = 47820;

    private final ServerSocket ss;
    private final Files.Source files;
    private final Control control;
    private final Gate gate;
    private volatile boolean closed;
    private static final int MAX_OPENING = 128;
    private final java.util.concurrent.ConcurrentLinkedDeque<Socket> opening = new java.util.concurrent.ConcurrentLinkedDeque<>();

    public Server(Files.Source files, Gate gate, Control control) throws IOException {
        this.files = files;
        this.gate = gate;
        this.control = control;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        try { s.bind(new InetSocketAddress(PORT)); }
        catch (IOException e) { s.close(); s = new ServerSocket(0); }
        ss = s;
        Thread t = new Thread(this::loop, "huddle-server");
        t.setDaemon(true);
        t.start();
    }

    public int port() { return ss.getLocalPort(); }

    private void loop() {
        while (!closed) {
            Socket s;
            try { s = ss.accept(); } catch (IOException e) { break; }
            if (opening.size() >= MAX_OPENING) {           // flood of half-open links: drop the oldest; real phones finish fast
                Socket old = opening.poll();
                if (old != null) try { old.close(); } catch (IOException ignored) { }
            }
            Thread t = new Thread(() -> handle(s), "huddle-link");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Takes a link that arrived another way (Bluetooth). Call off the main thread. */
    public void accept(Link l) {
        Thread t = new Thread(() -> handle(l, null), "huddle-link");
        t.setDaemon(true);
        t.start();
    }

    private void handle(Socket s) {
        opening.add(s);
        try { s.setSoTimeout(10000); handle(new Link.Tcp(s), s); }
        catch (IOException e) { try { s.close(); } catch (IOException ignored) { } }
        finally { opening.remove(s); }
    }

    /** Confirm a discovered room on this socket without joining it or asking for approval. */
    public static boolean probe(Socket connected, String rid) {
        if (rid == null || rid.isEmpty()) return false;
        try {
            Conn c = new Conn(connected, false);
            if (!c.sendNow(new Msg("probe").put("rid", rid))) return false;
            Msg answer = c.readOne();
            return "visible".equals(answer.type) && rid.equals(answer.str("rid"));
        } catch (IOException e) { return false; }
    }

    private void handle(Link l, Socket s) {
        Conn c;
        Msg first;
        try {
            c = new Conn(l, true);
            first = c.readOne();
            if (s != null) s.setSoTimeout(0);
        } catch (IOException e) {
            l.close();
            return;
        } finally {
            if (s != null) opening.remove(s);           // past the lock: no longer a half-open link
        }
        if ("probe".equals(first.type)) {
            String rid = first.str("rid");
            if (control != null && control.visible(rid)) c.sendNow(new Msg("visible").put("rid", rid));
            c.close();
            return;
        }
        if ("get".equals(first.type)) {
            if (gate != null && gate.allows(first.str("tok"))) Files.serve(c, first, files);
            else { c.sendNow(new Msg("nofile")); c.close(); }
            return;
        }
        if ("upgrade".equals(first.type) && control != null) { control.onUpgrade(c, first); return; }
        if ("upload".equals(first.type) && control != null) { control.onUpload(c, first); return; }
        if ("hello".equals(first.type) && control != null) { control.onHello(c, first); return; }
        c.close();
    }

    public void close() {
        closed = true;
        try { ss.close(); } catch (IOException ignored) { }
    }
}
