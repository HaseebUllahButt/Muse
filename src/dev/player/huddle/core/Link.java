package dev.player.huddle.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** One two-way byte link to another phone: a Wi-Fi socket or a Bluetooth channel. */
public interface Link {
    InputStream input() throws IOException;
    OutputStream output() throws IOException;
    void close();
    default void abort() { close(); }
    default boolean internet() { return false; }
    /** Address text of the other side (an IP for Wi-Fi). */
    String peer();
    default byte[] inviteKey() { return null; }
    default boolean invited() { return false; }
    /** Tells the other side we sent everything (where the link supports it). */
    default void endOutput() throws IOException { }
    /** True for slow links (Bluetooth): ask for small song copies. */
    default boolean slow() { return false; }

    default String route() {
        if (slow()) return "Bluetooth";
        if (invited()) return "Relay".equals(peer()) ? "relay" : "WebRTC";
        if (internet()) return "internet";
        return "Wi-Fi";
    }

    /** Opens a new link to the same place, for file transfers. */
    interface Dialer {
        Link dial() throws IOException;
        default Link transfer() throws IOException { return dial(); }
    }

    /** A Wi-Fi (TCP) link. */
    final class Tcp implements Link {
        public final Socket socket;
        @Override public String route() {
            java.net.InetAddress addr = socket.getInetAddress();
            return addr != null && addr.getHostAddress().startsWith("192.168.49.") ? "Wi-Fi Direct" : "Wi-Fi";
        }
        public Tcp(Socket s) throws IOException { socket = s; s.setTcpNoDelay(true); s.setKeepAlive(true); }
        @Override public InputStream input() throws IOException { return socket.getInputStream(); }
        @Override public OutputStream output() throws IOException { return socket.getOutputStream(); }
        @Override public void close() { try { socket.close(); } catch (IOException ignored) { } }
        @Override public String peer() { return socket.getInetAddress().getHostAddress(); }
        @Override public void endOutput() throws IOException { socket.shutdownOutput(); }

        /** Dials host:port with a time limit. */
        public static Dialer to(String host, int port, int timeoutMs) {
            return () -> {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, port), timeoutMs);
                s.setReceiveBufferSize(512 * 1024);
                return new Tcp(s);
            };
        }
    }
}
