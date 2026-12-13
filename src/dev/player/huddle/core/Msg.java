package dev.player.huddle.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** One small message: a type plus text fields. Plain Java so the laptop test tool can use it. */
public final class Msg {
    public final String type;
    // Local only. Stale voice must never delay transport controls.
    long expiresNs;
    private final LinkedHashMap<String, String> f = new LinkedHashMap<>();

    public Msg(String type) { this.type = type; }

    public Msg put(String k, Object v) { if (v != null) f.put(k, String.valueOf(v)); return this; }

    public String str(String k) { String v = f.get(k); return v == null ? "" : v; }

    public long lng(String k) {
        try { return Long.parseLong(f.get(k)); } catch (Exception e) { return 0; }
    }

    public int integer(String k) { return (int) lng(k); }

    public boolean bool(String k) { return "true".equals(f.get(k)); }

    public boolean has(String k) { return f.containsKey(k); }

    void write(DataOutputStream out) throws IOException {
        out.writeUTF(type);
        out.writeShort(f.size());
        for (Map.Entry<String, String> e : f.entrySet()) { out.writeUTF(e.getKey()); out.writeUTF(e.getValue()); }
    }

    /** A message never has more fields than this; more means a bad or hostile sender. */
    static final int MAX_FIELDS = 32;

    static Msg read(DataInputStream in) throws IOException {
        Msg m = new Msg(in.readUTF());
        int n = in.readUnsignedShort();
        if (n > MAX_FIELDS) throw new IOException("too many fields");
        for (int i = 0; i < n; i++) m.f.put(in.readUTF(), in.readUTF());
        return m;
    }

    @Override public String toString() { return type + f; }
}
