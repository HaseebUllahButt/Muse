package dev.player.huddle.core;

import java.io.File;
import java.io.FileOutputStream;
import java.net.Socket;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real encrypted links. The encoder can finish only after the receiver gets the first bytes. */
public final class StreamingTest implements HostCore.Events, GuestCore.Events {
    private HostCore host;
    private final CountDownLatch joined = new CountDownLatch(1);
    private final LinkedBlockingQueue<HostCore.Member> offers = new LinkedBlockingQueue<>();
    public void onJoinRequest(HostCore.Member m) { host.allow(m); }
    public void onMembersChanged() {}
    public void onCommand(HostCore.Member m, String cmd, int arg) {}
    public void onOffer(HostCore.Member m, TrackInfo t) { offers.add(m); }
    public void onWaiting(int code) {}
    public void onJoined(String room) { joined.countDown(); }
    public void onLeft(String why) {}
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    public void onState(String key, boolean play, long pos, long at) {}
    public void onMembers(List<String> names, int self) {}

    private final byte[] data = new byte[171123];
    private final File dir;
    private StreamingTest(File dir) {
        this.dir = dir;
        new Random(1).nextBytes(data);
        System.arraycopy("OggS".getBytes(), 0, data, 0, 4);
        data[4] = 0;
        data[26] = 1;
        data[27] = 19;
        System.arraycopy("OpusHead".getBytes(), 0, data, 28, 8);
    }

    private final class Encoder implements Files.StreamingSource, Files.Progress {
        final CountDownLatch started = new CountDownLatch(1);
        final File dest = new File(dir, "received.opus");
        final boolean cancel;
        volatile boolean stopped, overlap, complete;
        Encoder(boolean cancel) { this.cancel = cancel; }

        public File find(String key, String what, Files.Stream stream) {
            File part = new File(dir, "source.part"), file = new File(dir, "source.opus");
            try {
                try (FileOutputStream out = new FileOutputStream(part)) {
                    if (stream == null) return null;
                    stream.start(part, 50000, () -> stopped); // Actual size exceeds estimate.
                    out.write(data, 0, 70000);
                    overlap = started.await(3, TimeUnit.SECONDS);
                    if (cancel) { stopped = true; return null; }
                    out.write(data, 70000, data.length - 70000);
                }
                return part.renameTo(file) ? file : null;
            } catch (Exception e) { throw new AssertionError(e); }
            finally { part.delete(); }
        }

        public void on(long done, long total) {
            if (done == total) complete = true;
            else if (!dest.exists()) started.countDown();
        }
        void check(boolean ok) throws Exception {
            if (!overlap || ok == cancel || complete != ok || dest.exists() != ok)
                throw new AssertionError("Transfer state: " + overlap + "/" + ok + "/" + complete + "/" + cancel);
            if (ok && !Arrays.equals(data, java.nio.file.Files.readAllBytes(dest.toPath())))
                throw new AssertionError("Song changed");
            if (dir.list((d, name) -> name.startsWith("received.") && name.endsWith(".part")).length != 0)
                throw new AssertionError("Partial file remained");
            dest.delete();
        }
    }

    /** The Android caller runs the skip on the screen thread with network checks enabled. */
    public static void skipDuringDownload(File dir, java.util.function.Consumer<Runnable> onUi) throws Exception {
        StreamingTest test = new StreamingTest(dir);
        ThreadLocal<Boolean> skipping = new ThreadLocal<>();
        Udp sender = new Udp(), receiver = new Udp(new java.net.DatagramSocket((java.net.SocketAddress) null) {
            @Override public void send(java.net.DatagramPacket packet) throws java.io.IOException {
                if (Boolean.TRUE.equals(skipping.get()))
                    throw new AssertionError("Network on the screen thread");
                super.send(packet);
            }
        });
        byte[] secret = new byte[16];
        new java.security.SecureRandom().nextBytes(secret);
        sender.setSecret(secret);
        receiver.setSecret(secret);
        CountDownLatch serving = new CountDownLatch(1), release = new CountDownLatch(1);
        File dest = new File(dir, "skip.opus");
        File replacement = new File(dir, "next.opus");
        java.nio.file.Files.write(replacement.toPath(), test.data);
        test.host = new HostCore("Host", "skip", (key, what) -> {
            if ("old".equals(key)) {
                serving.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return replacement;
        }, test);
        try {
            sender.setAccept(test.host::acceptLink);
            InetSocketAddress target = receiver.punch(List.of(new InetSocketAddress("127.0.0.1", sender.port())), 2000);
            if (target == null) throw new AssertionError("Missing UDP path");
            CountDownLatch dialing = new CountDownLatch(1), finishDial = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
            Link.Dialer path = new Link.Dialer() {
                public Link dial() throws java.io.IOException { return receiver.connect(target, 2000); }
                public Link transfer() throws java.io.IOException {
                    if (attempts.incrementAndGet() == 1) {
                        dialing.countDown();
                        try {
                            if (!finishDial.await(3, TimeUnit.SECONDS)) throw new AssertionError("Late dial");
                        } catch (InterruptedException e) { throw new java.io.InterruptedIOException(); }
                    }
                    return dial();
                }
            };
            GuestCore guest = new GuestCore("127.0.0.1", 0, path, test);
            guest.connect("Guest", "guest", 0);
            if (!test.joined.await(3, TimeUnit.SECONDS)) throw new AssertionError("Join");
            try (var queued = guest.download("A"); var opening = guest.download("B")) {
                var early = java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> opening.fetch(OpusFile.NORMAL, dest, null));
                if (!dialing.await(3, TimeUnit.SECONDS)) throw new AssertionError("Did not dial");
                onUi.accept(() -> guest.prioritize("C"));
                onUi.accept(() -> guest.prioritize("A"));
                finishDial.countDown();
                if (early.get(3, TimeUnit.SECONDS) || queued.fetch(OpusFile.NORMAL, dest, null)
                        || opening.fetch("lrc", dest, null) || attempts.get() != 1 || dest.exists())
                    throw new AssertionError("A cancelled request started after a later skip");
            }
            var pending = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> guest.fetch("old", OpusFile.NORMAL, dest, null));
            if (!serving.await(3, TimeUnit.SECONDS)) throw new AssertionError("No download");
            onUi.accept(() -> {
                skipping.set(true);
                try { guest.prioritize("new"); }
                finally { skipping.remove(); }
            });
            if (pending.get(2, TimeUnit.SECONDS) || dest.exists()) throw new AssertionError("Skip failed");
            release.countDown();
            if (!guest.fetch("new", OpusFile.NORMAL, dest, null)
                    || !Arrays.equals(test.data, java.nio.file.Files.readAllBytes(dest.toPath()))
                    || test.host.connectedCount(System.nanoTime()) != 2
                    || dir.list((d, name) -> name.startsWith("skip.") && name.endsWith(".part")).length != 0)
                throw new AssertionError("Lost session or replacement song");
            onUi.accept(guest::leave);
            System.out.println("UDP skip and replacement song passed on one connection");
        } finally {
            release.countDown();
            test.host.close();
            receiver.close();
            sender.close();
            dest.delete();
            replacement.delete();
        }
    }

    private void run() throws Exception {
        Encoder download = new Encoder(false);
        File apk = new File(dir, "update.apk");
        java.nio.file.Files.write(apk.toPath(), data);
        host = new HostCore("Host", "id", (Files.StreamingSource) (k, what, stream) ->
                Files.UPDATE.equals(what) ? apk : download.find(k, what, stream), this);
        GuestCore guest = new GuestCore("127.0.0.1", host.port(), this);
        try {
            guest.connect("Guest", "guest", 0);
            if (!joined.await(3, TimeUnit.SECONDS)) throw new AssertionError("Join");
            download.check(guest.fetch("song", OpusFile.NORMAL, download.dest, download));
            TrackInfo song = new TrackInfo("guest-song", "Song", "Artist", "", "opus", 10000, data.length, false);
            if (!TrackInfo.from(song.fromPerson("Guest").into(new Msg("offer"))).extras
                    || TrackInfo.from(new Msg("track").put("key", "old")).extras)
                throw new AssertionError("Optional cover and lyric support");
            File extra = new File(dir, "extra");
            guest.offer(song, (key, what) -> extra);
            HostCore.Member contributor = offers.poll(3, TimeUnit.SECONDS);
            contributor.shareUpdate("v1.1.24");
            guest.shareUpdate("v1.1.25", (tag, what) -> apk);
            File received = new File(dir, "received.apk");
            if (!guest.fetch("v1.1.24", Files.UPDATE, received, null)
                    || !Arrays.equals(data, java.nio.file.Files.readAllBytes(received.toPath())))
                throw new AssertionError("Host update");
            received.delete();
            if (!host.fetchFrom(contributor, "v1.1.25", Files.UPDATE, received, null)
                    || !Arrays.equals(data, java.nio.file.Files.readAllBytes(received.toPath()))
                    || !"v1.1.25".equals(contributor.availableUpdate) || !"v1.1.24".equals(guest.availableUpdate))
                throw new AssertionError("Guest update");
            System.out.println("Local Huddle transfers in both directions passed");
            for (String kind : new String[]{"cover", "lyrics"}) {
                java.nio.file.Files.writeString(extra.toPath(), kind);
                File copy = new File(dir, "received");
                if (contributor == null || !host.fetchFrom(contributor, song.key, kind, copy, null)
                        || !kind.equals(java.nio.file.Files.readString(copy.toPath())))
                    throw new AssertionError("Missing " + kind);
            }
            CountDownLatch sending = new CountDownLatch(1), resume = new CountDownLatch(1);
            guest.offer(song, (key, what) -> {
                sending.countDown();
                try { resume.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return null;
            });
            HostCore.Member old = offers.poll(3, TimeUnit.SECONDS);
            if (old == null) throw new AssertionError("Missing offer");
            var skipped = new java.util.concurrent.atomic.AtomicBoolean();
            var pending = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    host.fetchFrom(old, song.key, OpusFile.NORMAL, download.dest, null, skipped::get));
            try {
                if (!sending.await(3, TimeUnit.SECONDS)) throw new AssertionError("Upload not started");
                skipped.set(true);
                host.cancelSuperseded();
                if (pending.get(2, TimeUnit.SECONDS) || download.dest.exists())
                    throw new AssertionError("Skipped upload finished");
            } finally { resume.countDown(); }
            for (boolean cancel : new boolean[]{true, false}) {
                Encoder upload = new Encoder(cancel);
                guest.offer(song, upload);
                HostCore.Member sender = offers.poll(3, TimeUnit.SECONDS);
                if (sender == null) throw new AssertionError("Offer");
                upload.check(host.fetchFrom(sender, song.key, OpusFile.NORMAL, upload.dest, upload));
            }
        } finally { guest.leave(); host.close(); }

        File file = new File(dir, "source.opus");
        // 1.1.12 clients never request chunks. Cached or older sources always send fixed sizes.
        Server server = new Server((Files.StreamingSource) (key, what, stream) -> stream == null ? file : null,
                "token"::equals, null);
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(3000);
            Conn old = new Conn(socket, false);
            old.sendNow(new Msg("get").put("key", "song").put("what", "opus").put("tok", "token"));
            Msg head = old.readOne();
            if (!"file".equals(head.type) || head.lng("size") != data.length
                    || !Arrays.equals(data, old.input().readNBytes(data.length)))
                throw new AssertionError("Legacy receiver");
        } finally { server.close(); }
        server = new Server((key, what) -> file, "token"::equals, null);
        try {
            if (!Files.fetch("127.0.0.1", server.port(), "token", "song", "opus", download.dest, null)
                    || !Arrays.equals(data, java.nio.file.Files.readAllBytes(download.dest.toPath())))
                throw new AssertionError("Legacy sender");
        } finally { server.close(); }
        // A song that cannot be converted must not look like a broken network link.
        server = new Server((Files.StreamingSource) (key, what, stream) -> {
            File part = new File(dir, "bad.part");
            try (FileOutputStream out = new FileOutputStream(part)) { stream.start(part, 50000, () -> false); }
            catch (java.io.IOException e) { throw new AssertionError(e); }
            return null;
        }, "token"::equals, null);
        try {
            if (Files.receiveOnce(null, Link.Tcp.to("127.0.0.1", server.port(), 5000), "token", "song", "opus",
                    download.dest, null, () -> false)) throw new AssertionError("Failed conversion accepted");
        } finally { server.close(); }
        System.out.println("Encrypted streaming, cancelled upload, retry and legacy transfers passed");
    }

    public static void main(String[] args) throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("muse-stream").toFile();
        try {
            new StreamingTest(dir).run();
            skipDuringDownload(dir, Runnable::run);
        }
        finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }
}
