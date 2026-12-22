package dev.player.huddle.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** An open but quiet Huddle link must let the phone rest, and still carry data and notice a lost phone. */
public final class IdleTest {
    private static Thread thread(String name) {
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals(name) && t.isAlive()) return t;
        return null;
    }

    /** How often all threads with this name woke up. */
    private static long wakes(String name) {
        long n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (!t.getName().equals(name)) continue;
            var info = ManagementFactory.getThreadMXBean().getThreadInfo(t.getId());
            if (info != null) n += info.getWaitedCount();
        }
        return n;
    }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static void internet() throws Exception {
        Udp a = new Udp(), b = new Udp();
        byte[] secret = new byte[16];
        new Random(7).nextBytes(secret);
        a.setSecret(secret);
        b.setSecret(secret);
        BlockingQueue<Link> accepted = new LinkedBlockingQueue<>();
        b.setAccept(accepted::add);
        try {
            InetSocketAddress to = a.punch(List.of(new InetSocketAddress("127.0.0.1", b.port())), 2000);
            check(to != null, "no path");
            Link near = a.connect(to, 2000), far = accepted.poll(2, TimeUnit.SECONDS);
            check(far != null, "no stream");
            DataOutputStream out = new DataOutputStream(near.output());
            DataInputStream in = new DataInputStream(far.input());
            out.writeInt(1);
            check(in.readInt() == 1, "first message");

            Thread.sleep(300);
            long before = wakes("huddle-udp-tick");
            Thread.sleep(2000);
            long woke = wakes("huddle-udp-tick") - before;
            check(woke <= 12, "a quiet link woke " + woke + " times in 2 s");

            // A message after the rest arrives at once, and lost packets are still sent again.
            long start = System.nanoTime();
            out.writeInt(2);
            check(in.readInt() == 2, "message after rest");
            check(System.nanoTime() - start < 500_000_000L, "slow after rest");
            Udp.testDrop = 0.25;
            byte[] song = new byte[120_000], got = new byte[song.length];
            new Random(9).nextBytes(song);
            Thread send = new Thread(() -> { try { near.output().write(song); } catch (Exception e) { throw new RuntimeException(e); } });
            send.start();
            in.readFully(got);
            Udp.testDrop = 0;
            send.join();
            check(Arrays.equals(song, got), "data changed");
            start = System.nanoTime();
            near.endOutput();
            check(in.read() == -1, "no end");
            check(System.nanoTime() - start < 1_000_000_000L, "slow end");
        } finally {
            Udp.testDrop = 0;
            a.close();
            b.close();
        }
    }

    private static void lostPhone() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Conn> open = new FutureTask<>(() -> new Conn(server.accept(), true));
            new Thread(open).start();
            Conn guest = new Conn(new Socket(server.getInetAddress(), server.getLocalPort()), false);
            Conn host = open.get(5, TimeUnit.SECONDS);
            CountDownLatch lost = new CountDownLatch(1);
            Conn.Handler quiet = new Conn.Handler() {
                @Override public void onMsg(Conn c, Msg m) { }
                @Override public void onClosed(Conn c) { if (c == host) lost.countDown(); }
            };
            host.start(quiet);
            guest.start(quiet);
            // The long limit comes first: a shorter one must still end on time.
            guest.setIdleLimit(60_000);
            Thread.sleep(50);
            host.setIdleLimit(600);
            for (int i = 0; i < 5; i++) { Thread.sleep(250); guest.send(new Msg("ping")); }
            check(!host.isClosed(), "closed a live link");
            long start = System.nanoTime();
            check(lost.await(2, TimeUnit.SECONDS), "a silent link stayed open");
            check(System.nanoTime() - start > 400_000_000L, "closed too early");
            guest.close();
        }
        // Closing the last link stops the watch without waiting for its long timeout.
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Conn> open = new FutureTask<>(() -> new Conn(server.accept(), true));
            new Thread(open).start();
            Conn guest = new Conn(new Socket(server.getInetAddress(), server.getLocalPort()), false);
            Conn host = open.get(5, TimeUnit.SECONDS);
            guest.setIdleLimit(60_000);
            check(thread("huddle-idle") != null, "no watch for a new link");
            guest.close();
            host.close();
        }
        long end = System.nanoTime() + 2_000_000_000L;
        while (thread("huddle-idle") != null && System.nanoTime() < end) Thread.sleep(20);
        check(thread("huddle-idle") == null, "the watch still runs with no links");
    }

    public static void main(String[] args) throws Exception {
        internet();
        lostPhone();
        System.out.println("IdleTest passed");
    }
}
