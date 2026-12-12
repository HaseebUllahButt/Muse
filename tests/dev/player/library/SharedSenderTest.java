package dev.player.library;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SharedSenderTest {
    private static final String OWNER = "2094d344-1749-3a44-902e-d7905c625e49";
    private static final String OTHER = SharedSender.tag("second phone");

    public static void main(String[] args) {
        check(!SharedSender.first(OTHER) && SharedSender.first(OWNER));
        java.util.HashSet<String> used = new java.util.HashSet<>();
        check(SharedSender.label("Haseeb (2)", OWNER, used).equals("Haseeb"));
        check(SharedSender.label("Haseeb", OTHER, used).equals("Haseeb (2)"));
        check(SharedSender.rank("Haseeb", OTHER) < SharedSender.rank("Aaron", OTHER));
        check(SharedSender.rank("Haseeb", OWNER) < SharedSender.rank("Haseeb", OTHER));
        for (String name : List.of("Haseeb", "HASEEB")) {
            for (String first : List.of(OTHER, OWNER)) {
                String second = first.equals(OWNER) ? OTHER : OWNER;
                Map<String,String> owners = new HashMap<>();
                String a = SharedSender.directory(name, first, owners::get);
                owners.put(SharedSender.key(a), first);
                String b = SharedSender.directory(name, second, owners::get);
                owners.put(SharedSender.key(b), second);
                check(a.equals(name) && b.equals(name + " (2)"));
                check(SharedSender.directory(name, second, owners::get).equals(b));
                check(SharedSender.directory(name, first, owners::get).equals(a));
                check(SharedSender.directory(SharedSender.key(name), "third", owners::get).endsWith(" (3)"));
                List<String> folders = new ArrayList<>(List.of("Aaron", a, b, "Zoe"));
                folders.sort(Comparator.comparingInt(f -> SharedSender.rank(f, owners.get(SharedSender.key(f)))));
                check(OWNER.equals(owners.get(SharedSender.key(folders.get(0)))));
            }
        }
        System.out.println("Sender folders and name conflicts passed");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
