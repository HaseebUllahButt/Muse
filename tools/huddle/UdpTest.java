package dev.player.huddle.core;

import java.io.*;
import java.net.*;
import java.util.*;

/** Laptop test of the direct UDP link: java dev.player.huddle.core.UdpTest <file> [dropRate] */
public class UdpTest {
    public static void main(String[] a) throws Exception {
        File f = new File(a[0]);
        Udp.testDrop = a.length > 1 ? Double.parseDouble(a[1]) : 0;
        byte[] secret = "test-secret-123".getBytes();
        Udp host = new Udp(), guest = new Udp();
        host.setSecret(secret); guest.setSecret(secret);
        Server srv = new Server((k, w) -> k.equals("song") ? f : null, tok -> tok.equals("ok"), null);
        host.setAccept(srv::accept);
        InetSocketAddress h = new InetSocketAddress("127.0.0.1", host.port()), g = new InetSocketAddress("127.0.0.1", guest.port());
        Thread t = new Thread(() -> { try { host.punch(List.of(g), 5000); } catch (InterruptedException ignored) { } });
        t.start();
        long t0 = System.nanoTime();
        InetSocketAddress got = guest.punch(List.of(h), 5000);
        t.join();
        System.out.printf("punched %s in %.0f ms%n", got, (System.nanoTime() - t0) / 1e6);
        for (int i = 0; i < 2; i++) {
            File dest = File.createTempFile("udp", ".bin");
            t0 = System.nanoTime();
            boolean ok = Files.fetch(guest.dialer(got), "ok", "song", "file", dest, null);
            double s = (System.nanoTime() - t0) / 1e9;
            boolean same = ok && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.file.Files.readAllBytes(dest.toPath()));
            System.out.printf("fetch %d: ok=%s identical=%s %.1f MB in %.2f s = %.1f MB/s (drop %.0f%%)%n", i, ok, same, f.length() / 1e6, s, f.length() / 1e6 / s, Udp.testDrop * 100);
            dest.delete();
        }
        File bad = File.createTempFile("udp", ".bin");
        boolean refused = !Files.fetch(guest.dialer(got), "wrong", "song", "file", bad, null);
        System.out.println("wrong pass refused: " + refused);
        System.exit(0);
    }
}
