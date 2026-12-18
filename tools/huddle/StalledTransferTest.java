package dev.player.huddle.core;

import java.io.File;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Slow checks run together. Both connections must close without sender intervention. */
public final class StalledTransferTest {
    public static void main(String[] args) throws Exception {
        CompletableFuture.allOf(run(true), run(false)).get(16, TimeUnit.SECONDS);
        System.out.println("Stalled handshake and stalled audio closed. No partial song remained.");
    }

    private static CompletableFuture<Void> run(boolean opening) {
        return CompletableFuture.runAsync(() -> {
            try (ServerSocket server = new ServerSocket(0)) {
                File dir = java.nio.file.Files.createTempDirectory("muse-stall").toFile();
                File dest = new File(dir, "song.opus");
                try {
                    long[] first = {0};
                    var fetch = CompletableFuture.supplyAsync(() -> Files.fetch("127.0.0.1", server.getLocalPort(),
                            "token", "song", OpusFile.NORMAL, dest, (done, total) -> first[0] = done));
                    try (Socket socket = server.accept()) {
                        socket.setSoTimeout(14000);
                        if (opening) {
                            while (socket.getInputStream().read() >= 0) { }
                        } else {
                            Conn c = new Conn(socket, true);
                            c.readOne();
                            c.sendNow(new Msg("file").put("size", 20_000_000));
                            c.output().write(new byte[32768]);
                            c.output().flush();
                            if (c.input().read() != -1) throw new AssertionError("Unexpected reply");
                        }
                    }
                    if (fetch.get(1, TimeUnit.SECONDS) || first[0] != (opening ? 0 : 32768) || dir.list().length != 0)
                        throw new AssertionError("Bad progress or incomplete song left behind");
                } finally {
                    for (File f : dir.listFiles()) f.delete();
                    dir.delete();
                }
            } catch (Exception e) { throw new AssertionError(e); }
        });
    }
}
