package dev.player.huddle;

import dev.player.huddle.core.Diag;
import android.content.Context;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.Link;
import org.webrtc.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** WebRTC carries the same encrypted control and transfer links as a nearby Huddle. */
final class RemotePeer implements PeerConnection.Observer {
    private static PeerConnectionFactory factory;
    private static synchronized PeerConnectionFactory factory(Context app) throws IOException {
        if (factory == null) {
            dev.player.updates.CallLibrary.load(app);
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app)
                    .setEnableInternalTracer(false)
                    .setNativeLibraryLoader(name -> true).createInitializationOptions());
            factory = PeerConnectionFactory.builder().createPeerConnectionFactory();
        }
        return factory;
    }

    private static final ExecutorService cleanup = Executors.newSingleThreadExecutor();
    private final HostCore host;
    private final PeerConnection pc;
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CountDownLatch gathered = new CountDownLatch(1);
    private final CountDownLatch addressReady = new CountDownLatch(1);
    private volatile boolean sawCandidate;
    private volatile Channel control;

    RemotePeer(Context app, HostCore host, List<PeerConnection.IceServer> servers) throws IOException {
        this.host = host;
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(servers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        pc = factory(app).createPeerConnection(config, this);
        if (pc == null) throw new IOException("Cannot start WebRTC");
    }

    private static final class Description implements SdpObserver {
        final CompletableFuture<SessionDescription> done = new CompletableFuture<>();
        @Override public void onCreateSuccess(SessionDescription s) { done.complete(s); }
        @Override public void onSetSuccess() { done.complete(null); }
        @Override public void onCreateFailure(String s) { done.completeExceptionally(new IOException(s)); }
        @Override public void onSetFailure(String s) { onCreateFailure(s); }
        SessionDescription await() throws Exception { return done.get(5, TimeUnit.SECONDS); }
    }

    synchronized String local() throws Exception {
        if (closed.get()) throw new IOException("Closed");
        Description created = new Description(), set = new Description();
        if (host == null) {
            control = open("control");
            pc.createOffer(created, new MediaConstraints());
        } else pc.createAnswer(created, new MediaConstraints());
        pc.setLocalDescription(set, created.await());
        set.await();
        // Android can report COMPLETE before the first network comes up.
        // Our only offer or answer must also allow time for a public address.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2500);
        gathered.await(1500, TimeUnit.MILLISECONDS);
        addressReady.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        if (closed.get()) throw new IOException("Closed");
        return pc.getLocalDescription().description;
    }

    synchronized void remote(String sdp) throws Exception {
        if (closed.get()) throw new IOException("Closed");
        Description set = new Description();
        pc.setRemoteDescription(set, new SessionDescription(host == null ?
                SessionDescription.Type.ANSWER : SessionDescription.Type.OFFER, sdp));
        set.await();
    }

    private synchronized Channel open(String label) throws IOException {
        if (closed.get()) throw new IOException("Connection ended");
        DataChannel dc = pc.createDataChannel(label, new DataChannel.Init());
        if (dc == null) throw new IOException("Channel failed");
        return new Channel(dc, label.equals("control"));
    }

    boolean connected() { return !closed.get() && control != null && !control.ended.get(); }
    Link control() throws IOException { return control.ready(); }
    Link transfer() throws IOException { return open("transfer").ready(); }

    @Override public void onDataChannel(DataChannel dc) {
        boolean first = "control".equals(dc.label());
        if (host == null || closed.get() || channels.size() >= 8 ||
                (first ? control != null : control == null || !"transfer".equals(dc.label()))) {
            cleanup.execute(() -> { dc.close(); dc.dispose(); });
            return;
        }
        Channel c = new Channel(dc, first);
        if (first) control = c;
        host.acceptLink(c);
    }

    void close() {
        if (!closed.compareAndSet(false, true)) return;
        gathered.countDown();
        addressReady.countDown();
        for (Channel c : channels) c.close();
        cleanup.execute(() -> { synchronized (this) { pc.dispose(); } });
    }

    @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
        Diag.log("WebRTC", "connection " + s);
        if (s == PeerConnection.IceConnectionState.FAILED || s == PeerConnection.IceConnectionState.CLOSED) close();
    }
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
        if (s == PeerConnection.IceGatheringState.COMPLETE) {
            if (sawCandidate) addressReady.countDown();
            gathered.countDown();
        }
    }
    @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
    @Override public void onIceConnectionReceivingChange(boolean b) {}
    @Override public void onIceCandidate(IceCandidate c) {
        sawCandidate = true;
        if (c.sdp.contains(" typ srflx") || c.sdp.contains(" typ relay")) addressReady.countDown();
    }
    @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
    @Override public void onAddStream(MediaStream s) {}
    @Override public void onRemoveStream(MediaStream s) {}
    @Override public void onRenegotiationNeeded() {}

    private final class Channel implements Link, DataChannel.Observer {
        final DataChannel dc;
        final boolean primary;
        final AtomicBoolean ended = new AtomicBoolean();
        final CountDownLatch opened = new CountDownLatch(1);
        // Never block the native callback thread. Bound both incoming and outgoing audio file queues.
        final BlockingQueue<byte[]> packets = new ArrayBlockingQueue<>(256);
        final byte[] eof = new byte[0];

        Channel(DataChannel dc, boolean primary) {
            this.dc = dc;
            this.primary = primary;
            channels.add(this);
            dc.registerObserver(this);
            onStateChange();
        }

        Channel ready() throws IOException {
            try {
                if (opened.await(primary ? 2 : 12, TimeUnit.SECONDS) && !ended.get()) return this;
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            close();
            throw new IOException("Remote link unavailable");
        }

        @Override public boolean invited() { return true; }
        @Override public boolean internet() { return true; }
        @Override public String peer() { return "Internet"; }
        @Override public void onStateChange() {
            if (ended.get()) return;
            switch (dc.state()) {
                case OPEN: opened.countDown(); break;
                case CLOSING: case CLOSED: close(); break;
            }
        }
        @Override public void onBufferedAmountChange(long old) {}
        @Override public void onMessage(DataChannel.Buffer b) {
            if (ended.get()) return;
            int len = b.data.remaining();
            if (!b.binary || len == 0 || len > 16384) { close(); return; }
            byte[] packet = new byte[len];
            b.data.get(packet);
            if (!packets.offer(packet)) close();
        }

        @Override public InputStream input() {
            return new InputStream() {
                byte[] data;
                int at;
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
                }
                @Override public int read(byte[] buf, int off, int len) throws IOException {
                    if (len == 0) return 0;
                    if (data == eof) return -1;
                    if (data == null || at == data.length) {
                        try { data = packets.poll(primary ? 60 : 370, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { throw new InterruptedIOException(); }
                        if (data == null) throw new IOException("Voice or transfer timed out");
                        if (data == eof) return -1;
                        at = 0;
                    }
                    int n = Math.min(len, data.length-at);
                    System.arraycopy(data, at, buf, off, n);
                    at += n;
                    return n;
                }
            };
        }

        @Override public OutputStream output() {
            return new OutputStream() {
                @Override public void write(int b) throws IOException { write(new byte[]{(byte)b}); }
                @Override public void write(byte[] buf, int off, int len) throws IOException {
                    ready();
                    while (len > 0) {
                        int n = Math.min(primary ? 16384 : 8192, len);
                        synchronized (Channel.this) {
                            if (ended.get()) throw new IOException("Closed");
                            if (dc.bufferedAmount() < (primary ? 65536 : 98304)) {
                                if (!dc.send(new DataChannel.Buffer(ByteBuffer.wrap(buf,off,n), true)))
                                    throw new IOException("Send failed");
                                off += n; len -= n;
                                continue;
                            }
                        }
                        try { Thread.sleep(4); }
                        catch (InterruptedException e) { throw new InterruptedIOException(); }
                    }
                }
            };
        }

        @Override public void close() {
            if (!ended.compareAndSet(false, true)) return;
            opened.countDown();
            if (!packets.offer(eof)) { packets.clear(); packets.offer(eof); }
            cleanup.execute(() -> {
                synchronized (this) { dc.unregisterObserver(); dc.close(); dc.dispose(); }
                channels.remove(this);
            });
            if (primary) RemotePeer.this.close();
        }
    }
}
