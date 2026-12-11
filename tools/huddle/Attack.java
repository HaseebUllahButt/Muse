package dev.player.huddle.core;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * Stranger tests against a Huddle host: java dev.player.huddle.core.Attack <ip> <port>
 * Each check prints PASS or FAIL. The host must stay up and still let a real phone in at the end.
 */
public class Attack {
    static String ip; static int port;
    static int pass, fail;

    static void say(String what, boolean ok, String info) {
        if (ok) pass++; else fail++;
        System.out.printf("%-44s %s  %s%n", what, ok ? "PASS" : "FAIL", info);
    }

    static Socket raw() throws IOException { Socket s = new Socket(); s.connect(new InetSocketAddress(ip, port), 3000); s.setSoTimeout(15000); return s; }

    /** Milliseconds until the host closes this socket, or -1 if it did not within the limit. */
    static long closedWithin(Socket s, int limitMs) throws IOException {
        long t = System.currentTimeMillis();
        if (s.isClosed()) return 0;                 // our side saw the host close it already
        s.setSoTimeout(limitMs);
        try { InputStream in = s.getInputStream(); byte[] b = new byte[4096]; while (in.read(b) >= 0) { } }
        catch (SocketTimeoutException e) { return -1; }
        catch (IOException e) { /* reset counts as closed */ }
        return System.currentTimeMillis() - t;
    }

    static Msg hello(String id) { return new Msg("hello").put("v", HostCore.VERSION).put("name", "Tester").put("id", id).put("fport", 0); }

    /** A real join: true if the host answers "wait" or "welcome". */
    static boolean realJoin(String id) {
        try (Socket s = raw()) {
            Conn c = new Conn(s, false);
            c.sendNow(hello(id));
            Msg m = c.readOne();
            c.close();
            return m.type.equals("wait") || m.type.equals("welcome");
        } catch (IOException e) { return false; }
    }

    public static void main(String[] a) throws Exception {
        ip = a[0]; port = Integer.parseInt(a[1]);
        Random r = new Random(1);

        try (Socket s = raw()) {
            byte[] junk = new byte[4096]; r.nextBytes(junk);
            s.getOutputStream().write(junk); s.getOutputStream().flush();
            long ms = closedWithin(s, 5000);
            say("random bytes are refused", ms >= 0, ms >= 0 ? "closed after " + ms + " ms" : "still open");
        } catch (IOException e) { say("random bytes are refused", true, "closed at once"); }

        try (Socket s = raw()) {
            long ms = closedWithin(s, 15000);
            say("silent link is closed", ms >= 0 && ms <= 12000, ms >= 0 ? "after " + ms + " ms" : "still open after 15 s");
        }

        try (Socket s = raw()) {
            Conn c = new Conn(s, false);
            c.sendNow(new Msg("get").put("tok", "not-a-member").put("key", "x").put("what", "file"));
            Msg m = c.readOne();
            say("file asked with a wrong pass is refused", m.type.equals("nofile"), "answer " + m.type);
        }

        try (Socket s = raw()) {
            Conn c = new Conn(s, false);
            c.sendNow(new Msg("hello").put("v", 999).put("name", "Old").put("id", "old1").put("fport", 0));
            Msg m = c.readOne();
            say("wrong app version is told to update", m.type.equals("bye") && "version".equals(m.str("why")), "answer " + m);
        }

        try (Socket s = raw()) {
            Conn c = new Conn(s, false);
            Msg big = new Msg("hello");
            for (int i = 0; i < 5000; i++) big.put("f" + i, "x".repeat(200));
            long t = System.currentTimeMillis();
            try { c.sendNow(big); } catch (Exception ignored) { }
            long ms = closedWithin(s, 8000);
            say("giant message is refused", ms >= 0, ms >= 0 ? "closed after " + (System.currentTimeMillis() - t) + " ms" : "still open");
        }

        try (Socket s = raw()) {
            Conn c = new Conn(s, false);   // lock done; now send a frame that claims to be 100 MB
            DataOutputStream o = new DataOutputStream(s.getOutputStream());
            o.writeInt(100_000_000); o.flush();
            long ms = closedWithin(s, 5000);
            say("oversized frame is refused", ms >= 0, ms >= 0 ? "closed after " + ms + " ms" : "still open");
        }

        try (Socket s = raw()) {
            Conn c = new Conn(s, false);   // valid lock, then bytes changed on the way
            DataOutputStream o = new DataOutputStream(s.getOutputStream());
            o.writeInt(64); byte[] fake = new byte[64]; r.nextBytes(fake); o.write(fake); o.flush();
            long ms = closedWithin(s, 5000);
            say("changed bytes are refused", ms >= 0, ms >= 0 ? "closed after " + ms + " ms" : "still open");
        }

        // Flood: 300 silent links at once, then a real phone must still get in.
        List<Socket> flood = new ArrayList<>();
        for (int i = 0; i < 300; i++) { try { flood.add(raw()); } catch (IOException e) { break; } }
        long t = System.currentTimeMillis();
        boolean inDuring = realJoin("real-during-flood");
        say("real phone joins during a 300-link flood", inDuring, flood.size() + " links open, " + (System.currentTimeMillis() - t) + " ms");
        for (Socket s : flood) try { s.close(); } catch (IOException ignored) { }
        Thread.sleep(1500);
        say("real phone joins after the flood", realJoin("real-after-flood"), "");

        // Too many phones: keep fake members linked until the host says it is full.
        List<Conn> fakes = new ArrayList<>();
        String full = "";
        for (int i = 0; i < 30 && full.isEmpty(); i++) {
            try {
                Socket s = raw();
                Conn c = new Conn(s, false);
                c.sendNow(hello("fake" + i));
                Msg m = c.readOne();
                if (m.type.equals("bye")) full = "host said '" + m.str("why") + "' at phone " + (i + 1);
                else { fakes.add(c); Thread ping = new Thread(() -> { while (!c.isClosed()) { c.send(new Msg("ping").put("t0", 0)); try { Thread.sleep(1000); } catch (InterruptedException e) { return; } } }); ping.setDaemon(true); ping.start(); }
            } catch (IOException e) { full = "link failed at phone " + (i + 1) + ": " + e.getMessage(); break; }
        }
        say("host caps the number of phones", full.contains("full"), full.isEmpty() ? "30 phones let in" : full);
        for (Conn c : fakes) c.close();
        Thread.sleep(2000);

        // A phone that goes quiet (walked out of range) is dropped by the host.
        try (Socket s = raw()) {
            Conn c = new Conn(s, false);
            c.sendNow(hello("quiet1"));
            c.readOne();
            long ms = closedWithin(s, 25000);
            say("quiet phone is dropped by the host", ms >= 0 && ms <= 20000, ms >= 0 ? "after " + ms + " ms" : "still linked after 25 s");
        }

        say("host still up: real phone joins at the end", realJoin("real-end"), "");
        System.out.println("== " + pass + " pass, " + fail + " fail");
    }
}
