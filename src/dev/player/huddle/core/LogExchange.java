package dev.player.huddle.core;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;

/** Only approved connections can request this session's tail. A guest asks via the host. */
public final class LogExchange {
    public interface Source { byte[] read() throws Exception; }
    public static volatile Source source;
    public static final int MAX = 256 * 1024;
    private static final int TOTAL = 1600 * 1024, CHUNK = 1536;
    private static final ScheduledExecutorService io = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "huddle-logs");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public static final class Report {
        public final List<byte[]> phones = new ArrayList<>();
        public int expected;
    }

    static byte[] compress(byte[] bytes, int limit) throws IOException {
        for (int n = bytes.length; ; n = Math.min(n * 3 / 4, limit - 1024)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (GZIPOutputStream zip = new GZIPOutputStream(buffer)) {
                zip.write(bytes, bytes.length - n, n);
            }
            if (buffer.size() <= limit) return buffer.toByteArray();
            if (n < 1024 || limit <= 1024) throw new IOException("Limit too small");
        }
    }

    static final class Tail {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean add(Msg m, int limit) {
            String data = m.str("data");
            if (data.length() > CHUNK * 4 / 3 || data.isEmpty() || m.lng("offset") != bytes.size()) return false;
            try {
                byte[] part = Base64.getDecoder().decode(data);
                if (bytes.size() + part.length > limit) return false;
                bytes.write(part, 0, part.length);
                return true;
            } catch (IllegalArgumentException invalid) { return false; }
        }
    }

    private static Msg message(String type, long id) { return new Msg(type).put("round", id); }

    static Msg part(long id, byte[] data, int offset, int size) {
        int end = Math.min(offset + size, data.length);
        return message("logData", id).put("offset", offset).put("last", end == data.length)
                .put("data", Base64.getEncoder().encodeToString(Arrays.copyOfRange(data, offset, end)));
    }

    // Keep at most one small piece in the writer. Pause during voice and song traffic.
    private static final class Reply implements Runnable {
        final Conn to;
        final long id, deadline = System.nanoTime() + 30_000_000_000L;
        final Report report;
        int phone, offset;

        Reply(Conn to, long id, Report report) {
            this.to = to;
            this.id = id;
            this.report = report;
        }

        @Override public void run() {
            if (to.isClosed() || System.nanoTime() > deadline) return;
            boolean slow = to.link.slow();
            if (phone == report.phones.size()) {
                to.send(message("logDone", id).put("expected", report.expected));
                return;
            }
            byte[] data = report.phones.get(phone);
            int size = slow ? 384 : CHUNK;
            if (to.sendIdle(part(id, data, offset, size))) {
                offset += size;
                if (offset >= data.length) { phone++; offset = 0; }
            }
            io.schedule(this, slow ? 65 : 20, TimeUnit.MILLISECONDS);
        }
    }

    private long round, nextRequest;
    private boolean viaHost;
    private int limit, received;
    private Report report;
    private final Map<Conn,Tail> pending = new HashMap<>();
    private CompletableFuture<Report> result;

    synchronized CompletableFuture<Report> collect(List<Conn> peers, boolean viaHost, boolean slowReturn) {
        if (result != null) return result;
        this.viaHost = viaHost;
        round = ThreadLocalRandom.current().nextLong();
        long id = round;
        report = new Report();
        report.expected = peers.size();
        limit = Math.min(slowReturn ? 32 * 1024 : MAX, TOTAL / (peers.size() + 1));
        received = 0;
        CompletableFuture<Report> future = result = new CompletableFuture<>();
        for (Conn c : peers) {
            if (!c.acceptsLogs || c.isClosed()) continue;
            pending.put(c, new Tail());
            c.send(message("logAsk", id).put("limit", limit));
        }
        if (pending.isEmpty()) finish(id);
        else io.schedule(() -> finish(id), viaHost ? 55 : 24, TimeUnit.SECONDS);
        return future;
    }

    private synchronized void finish(long id) {
        if (result == null || id != round) return;
        CompletableFuture<Report> done = result;
        result = null;
        pending.clear();
        Report completed = report;
        report = null;
        completed.expected = Math.max(completed.expected, completed.phones.size());
        done.complete(completed);
    }

    synchronized void receive(Conn c, Msg m) {
        Tail tail = pending.get(c);
        if (tail == null || m.lng("round") != round) return;
        if ("logDone".equals(m.type)) {
            if (viaHost) report.expected = Math.max(1, Math.min(HostCore.MAX_MEMBERS, m.integer("expected")));
            pending.remove(c);
            if (pending.isEmpty()) finish(round);
        } else if (report.phones.size() < HostCore.MAX_MEMBERS && received < TOTAL
                && tail.add(m, Math.min(limit, TOTAL - received)) && m.bool("last")) {
            received += tail.bytes.size();
            report.phones.add(tail.bytes.toByteArray());
            if (viaHost) pending.put(c, new Tail());
            else {
                pending.remove(c);
                if (pending.isEmpty()) finish(round);
            }
        }
    }

    synchronized void answer(Conn requester, Msg ask, List<HostCore.Member> members) {
        long now = System.nanoTime();
        if (source == null || (nextRequest != 0 && now < nextRequest) || result != null) return;
        Source current = source;
        nextRequest = now + 30_000_000_000L;
        long id = ask.lng("round");
        List<Conn> others = new ArrayList<>();
        if (members != null) for (HostCore.Member m : members) if (m.conn != requester) others.add(m.conn);
        int cap = Math.min(requester.link.slow() ? 32 * 1024 : MAX, TOTAL / (others.size() + 1));
        int size = Math.max(4096, Math.min(cap, ask.integer("limit")));
        collect(others, false, requester.link.slow()).thenAcceptAsync(files -> {
            Report reply = new Report();
            reply.expected = files.expected + 1;
            if (requester.isClosed() || source != current) return;
            try { reply.phones.add(compress(current.read(), size)); }
            catch (Exception ignored) { Diag.log("logs", "session unavailable"); }
            reply.phones.addAll(files.phones);
            if (source != current) return;
            new Reply(requester, id, reply).run();
        }, io);
    }
}
