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

    public final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private volatile Handler handler;
    private volatile boolean closed;
    /** Free slot for the owner (for example the member record). */
    public volatile Object tag;

    public Conn(Socket s) throws IOException {
        socket = s;
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
    }

    /** The buffered input, for raw file bytes after a header message. */
    java.io.InputStream input() { return in; }

    /** Reads the first message before the reader thread starts. */
    Msg readOne() throws IOException { return Msg.read(in); }

    public void start(Handler h) {
        handler = h;
        Thread t = new Thread(() -> {
            try {
                while (!closed) handler.onMsg(this, Msg.read(in));
            } catch (IOException e) {
                // link ended
            } finally {
                close();
            }
        }, "huddle-conn");
        t.setDaemon(true);
        t.start();
    }

    /** Sends a message. Returns false if the link is gone. */
    public boolean send(Msg m) {
        if (closed) return false;
        try {
            synchronized (out) { m.write(out); out.flush(); }
            return true;
        } catch (IOException e) {
            close();
            return false;
        }
    }

    public String remoteIp() { return socket.getInetAddress().getHostAddress(); }

    public boolean isClosed() { return closed; }

    public void close() {
        if (closed) return;
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
        Handler h = handler;
        if (h != null) h.onClosed(this);
    }
}
