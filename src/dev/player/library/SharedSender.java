package dev.player.library;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** A library label, independent of the Huddle name and the media file path. */
public final class SharedSender {
    private static final String FIRST = "2094d344-1749-3a44-902e-d7905c625e49";
    private static final String SIGNATURE = "Haseeb";

    private SharedSender() {}

    /** A separate, stable label for music. Never use it to approve a connection. */
    public static String tag(String id) {
        if (id == null || id.isEmpty()) return "";
        return UUID.nameUUIDFromBytes(("crate-share:" + id).getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static String key(String name) { return name.toLowerCase(Locale.ROOT); }

    /** Return the first unused directory, or the sender's existing directory. */
    public static String directory(String name, String sender, Function<String, String> lookup) {
        for (int i = 1; ; i++) {
            String candidate = i == 1 ? name : name + " (" + i + ")";
            String existing = lookup.apply(key(candidate));
            if (existing == null || existing.equals(sender)) return candidate;
        }
    }

    public static boolean first(String sender) { return FIRST.equals(sender); }

    public static int rank(String name, String sender) {
        if (first(sender)) return 0;
        if (SIGNATURE.equalsIgnoreCase(name)) return 1;
        return 2;
    }

    /** Assign labels after sorting so the owner's phone also gets the plain name when it shared second. */
    public static String label(String name, String sender, Set<String> used) {
        String base = first(sender) ? SIGNATURE : name;
        if (used.add(key(base))) return base;
        for (int i = 2; ; i++) {
            String next = base + " (" + i + ")";
            if (used.add(key(next))) return next;
        }
    }
}
