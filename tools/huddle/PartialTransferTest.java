package dev.player.huddle.core;

import java.io.File;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Interrupt a file on a real Huddle link and check that only a complete retry is visible. */
public class PartialTransferTest {
    public static void main(String[] args) throws Exception {
        byte[] song = Files.readAllBytes(new File(args[0]).toPath());
        File dir = Files.createTempDirectory("muse-partial").toFile();
        File dest = new File(dir, "test.opus");
        try {
            if (send(song, song.length / 2, dest) || dir.list().length != 0)
                throw new AssertionError("partial song remained");
            if (send(new byte[4096], 4096, dest) || dir.list().length != 0)
                throw new AssertionError("invalid audio remained");
            if (!send(song, song.length, dest) || !java.util.Arrays.equals(song, Files.readAllBytes(dest.toPath())))
                throw new AssertionError("clean retry");
            System.out.println("Half transfer and invalid audio discarded. Retry matched all " + song.length + " bytes.");
        } finally {
            dest.delete();
            dir.delete();
        }
    }

    private static boolean send(byte[] data, int count, File dest) throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Void> sender = CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    Conn c = new Conn(socket, true);
                    c.readOne();
                    c.sendNow(new Msg("file").put("size", data.length));
                    c.output().write(data, 0, count);
                    c.output().flush();
                    c.link.endOutput();
                    c.input().read();
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            boolean ok = dev.player.huddle.core.Files.fetch("127.0.0.1", server.getLocalPort(), "test", "song",
                    OpusFile.NORMAL, dest, null);
            sender.get(5, TimeUnit.SECONDS);
            return ok;
        }
    }
}
