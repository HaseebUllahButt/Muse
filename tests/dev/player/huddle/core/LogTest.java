package dev.player.huddle.core;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

public final class LogTest {
    public static void main(String[] args) throws Exception {
        byte[] raw = new byte[1024 * 1024];
        new Random(4).nextBytes(raw);
        byte[] zip = LogExchange.compress(raw, LogExchange.MAX);
        if (zip.length > LogExchange.MAX) throw new AssertionError("too large");
        LogExchange.Tail tail = new LogExchange.Tail();
        for (int i = 0; i < zip.length; i += 1536) {
            Msg part = LogExchange.part(42, zip, i, 1536);
            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            part.write(new DataOutputStream(wire));
            Msg decoded = Msg.read(new DataInputStream(new ByteArrayInputStream(wire.toByteArray())));
            if (!tail.add(decoded, zip.length) || tail.add(decoded, zip.length)) throw new AssertionError("offset");
            if (new LogExchange.Tail().add(decoded, 1)) throw new AssertionError("limit");
            if (decoded.bool("last") != (i + 1536 >= zip.length)) throw new AssertionError("last");
        }
        byte[] end = new GZIPInputStream(new ByteArrayInputStream(tail.bytes.toByteArray())).readAllBytes();
        if (!Arrays.equals(end, Arrays.copyOfRange(raw, raw.length - end.length, raw.length)))
            throw new AssertionError("wrong tail");
        System.out.println("Log chunks passed");
    }
}
