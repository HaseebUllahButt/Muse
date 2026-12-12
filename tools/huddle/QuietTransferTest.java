package dev.player.huddle.core;

import java.io.File;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;

/** The file link must outlive a quiet encoder. Run separately from the fast checks. */
public class QuietTransferTest {
    public static void main(String[] args) throws Exception {
        File song = new File(args[0]);
        if (!OpusFile.hasHeader(song)) throw new IllegalArgumentException("Use an Opus file");
        File copy = File.createTempFile("quiet-transfer", ".opus");
        Udp host = new Udp(), guest = new Udp();
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        host.setSecret(secret);
        guest.setSecret(secret);
        Server server = new Server((key, what) -> {
            try { Thread.sleep(24_000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            return song;
        }, "test"::equals, null);
        try {
            host.setAccept(server::accept);
            InetSocketAddress target = guest.punch(List.of(new InetSocketAddress("127.0.0.1", host.port())), 3000);
            if (target == null || !Files.fetch(guest.dialer(target), "test", "song", OpusFile.NORMAL, copy, null)
                    || java.nio.file.Files.mismatch(song.toPath(), copy.toPath()) != -1)
                throw new AssertionError("Lost transfer while preparing Opus");
            System.out.println("File matched after 24 seconds of preparation");
        } finally {
            guest.close();
            host.close();
            server.close();
            copy.delete();
        }
    }
}
