package dev.player.huddle.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Listens for other phones. A link starts with "get" (file) or "hello" (control). */
public final class Server {
    public interface Control { void onHello(Conn c, Msg hello); }
    /** Says if a pass may get files. */
    public interface Gate { boolean allows(String token); }

    /** Preferred port; any free port is used if it is taken. */
    public static final int PORT = 47820;

    private final ServerSocket ss;
    private final Files.Source files;
    private final Control control;
    private final Gate gate;
    private volatile boolean closed;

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
            Thread t = new Thread(() -> handle(s), "huddle-link");
            t.setDaemon(true);
            t.start();
        }
    }

    private void handle(Socket s) {
        Conn c;
        try {
            s.setSoTimeout(10000);
            c = new Conn(s, true);
            Msg first = c.readOne();
            s.setSoTimeout(0);
            if ("get".equals(first.type)) {
                if (gate != null && gate.allows(first.str("tok"))) Files.serve(c, first, files);
                else { c.sendNow(new Msg("nofile")); c.close(); }
                return;
            }
            if ("hello".equals(first.type) && control != null) { control.onHello(c, first); return; }
            c.close();
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    public void close() {
        closed = true;
        try { ss.close(); } catch (IOException ignored) { }
    }
}
