package dev.player.huddle;

import dev.player.huddle.core.Diag;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import okhttp3.*;
import okio.ByteString;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Separate encrypted control and file sockets over HTTPS when both direct and TURN paths fail.
 * Stream 1 carries controls. Other streams carry files. An empty packet closes a stream. */
final class RemoteRelay extends WebSocketListener {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false)
            .pingInterval(15, TimeUnit.SECONDS).build();
    private final HostCore host;
    private final byte[] key;
    private final WebSocket socket, bulk;
    private final CountDownLatch filesReady = new CountDownLatch(1);
    private final CountDownLatch opened = new CountDownLatch(1);
    private final ConcurrentHashMap<Integer, Stream> streams = new ConcurrentHashMap<>();
    // Two file requests can open in order but send their first packet in either order.
    private final java.util.Set<Integer> seen = ConcurrentHashMap.newKeySet();
    private final AtomicInteger sequence = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    RemoteRelay(HostCore host, byte[] key, String url, String token, String session) throws IOException {
        this.host = host;
        this.key = key;
        Request request = new Request.Builder().url(url).header("X-Muse-Token", token)
                .header("X-Muse-Session", session).build();
        socket = CLIENT.newWebSocket(request, this);
        bulk = CLIENT.newWebSocket(request.newBuilder().header("X-Muse-Bulk","1").build(), this);
        try {
            if (opened.await(9,TimeUnit.SECONDS) && !closed.get()) return;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        socket.cancel();
        bulk.cancel();
        throw new IOException("Relay unavailable");
    }

    synchronized Link open() throws IOException {
        if (closed.get() || streams.size() >= 8) throw new IOException("Relay closed or busy");
        Stream s = new Stream(sequence.incrementAndGet());
        streams.put(s.id,s);
        if (closed.get()) { s.finish(); throw new IOException("Relay closed"); }
        return s;
    }

    @Override public void onOpen(WebSocket ws, Response response) { if (ws == socket) opened.countDown(); }
    @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
        if (!closed.get()) Diag.log("relay", "failed " + t.getClass().getSimpleName()
                + (response == null ? "" : " HTTP " + response.code()));
        finish();
    }
    @Override public void onClosing(WebSocket ws, int code, String reason) {
        if (!closed.get()) Diag.log("relay", "closing code=" + code);
        finish();
        ws.close(1000,null);
    }
    @Override public void onClosed(WebSocket ws, int code, String reason) { finish(); }

    private void finish() {
        if (!closed.compareAndSet(false,true)) return;
        opened.countDown();
        filesReady.countDown();
        if (socket != null) socket.close(1000,null);
        if (bulk != null) bulk.close(1000,null);
        for (Stream s : streams.values()) s.finish();
    }

    void close() { finish(); }

    @Override public void onMessage(WebSocket ws, ByteString packet) {
        if (closed.get()) return;
        if (ws == bulk && packet.size() == 1) { filesReady.countDown(); return; }
        if (packet.size() < 4 || packet.size() > 16388) { close(); return; }
        ByteBuffer data = packet.asByteBuffer();
        int id = data.getInt();
        if (id < 1 || (ws == socket) != (id == 1)) { close(); return; }
        Stream s = streams.get(id);
        if (!data.hasRemaining()) {
            if (s != null) s.finish();
            if (id == 1) close();
            return;
        }
        if (s == null) {
            // Only guests open streams. Ignore late data after a cancelled transfer.
            if (host == null || id <= sequence.get() - 16 || !seen.add(id)) return;
            if (id != 1 && !streams.containsKey(1) || streams.size() >= 8) { close(); return; }
            int highest = sequence.accumulateAndGet(id, Math::max);
            seen.removeIf(old -> old <= highest - 16);
            s = new Stream(id);
            streams.put(id,s);
            host.acceptLink(s);
        }
        byte[] b = new byte[data.remaining()];
        data.get(b);
        if (!s.queue.offer(b)) s.close();
    }

    private final class Stream implements Link {
        final int id;
        final WebSocket pipe;
        final AtomicBoolean ended = new AtomicBoolean();
        final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
        final byte[] eof = new byte[0];
        Stream(int id) { this.id = id; pipe = id == 1 ? socket : bulk; }

        @Override public boolean invited() { return true; }
        @Override public boolean internet() { return true; }
        @Override public String peer() { return "Relay"; }
        @Override public byte[] inviteKey() { return key; }

        @Override public InputStream input() {
            return new InputStream() {
                byte[] current;
                int index;
                @Override public int read() throws IOException {
                    byte[] b = new byte[1];
                    return read(b,0,1) < 0 ? -1 : b[0] & 255;
                }
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    if (len == 0) return 0;
                    if (current == eof) return -1;
                    if (current == null || index == current.length) {
                        try { current = queue.poll(id == 1 ? 60 : 370,TimeUnit.SECONDS); }
                        catch (InterruptedException e) { throw new InterruptedIOException(); }
                        if (current == null) throw new IOException("Relay timeout");
                        if (current == eof) return -1;
                        index = 0;
                    }
                    int n = Math.min(len,current.length-index);
                    System.arraycopy(current,index,b,off,n);
                    index += n;
                    return n;
                }
            };
        }

        @Override public OutputStream output() {
            return new OutputStream() {
                @Override public void write(int b) throws IOException { write(new byte[]{(byte)b}); }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    if (id != 1) {
                        try {
                            if (!filesReady.await(12,TimeUnit.SECONDS)) throw new IOException("File relay unavailable");
                        } catch (InterruptedException e) { throw new InterruptedIOException(); }
                    }
                    while (len > 0) {
                        if (ended.get() || closed.get()) throw new IOException("Relay closed");
                        if (id != 1 && pipe.queueSize() > 98304) {
                            try { Thread.sleep(4); } catch (InterruptedException e) { throw new InterruptedIOException(); }
                            continue;
                        }
                        int n = Math.min(16384,len);
                        byte[] message = ByteBuffer.allocate(4+n).putInt(id).put(b,off,n).array();
                        if (!pipe.send(ByteString.of(message))) throw new IOException("Relay send failed");
                        len -= n;
                        off += n;
                    }
                }
            };
        }

        boolean finish() {
            if (!ended.compareAndSet(false,true)) return false;
            streams.remove(id,this);
            if (!queue.offer(eof)) { queue.clear(); queue.offer(eof); }
            return true;
        }

        @Override public void close() {
            if (!finish()) return;
            pipe.send(ByteString.of(ByteBuffer.allocate(4).putInt(id).array()));
            if (id == 1) RemoteRelay.this.close();
        }
    }
}
