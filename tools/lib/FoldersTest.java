import dev.player.library.MusicFolders;
import java.util.*;

/** Laptop test for MusicFolders path rules. */
public class FoldersTest {
    static int fails;
    static void eq(Object got, Object want, String what) {
        boolean ok = Objects.equals(got, want);
        System.out.println((ok ? "  ok   " : "  FAIL ") + what + (ok ? "" : "  got=" + got + " want=" + want));
        if (!ok) fails++;
    }
    public static void main(String[] a) {
        eq(MusicFolders.pathFromDocId("primary:Music"), "/storage/emulated/0/Music", "primary Music");
        eq(MusicFolders.pathFromDocId("primary:Music/Urdu/"), "/storage/emulated/0/Music/Urdu", "nested, trailing slash");
        eq(MusicFolders.pathFromDocId("primary:"), "/storage/emulated/0", "storage root");
        eq(MusicFolders.pathFromDocId("1234-ABCD:Songs"), "/storage/1234-ABCD/Songs", "SD card");
        eq(MusicFolders.pathFromDocId("raw:/storage/x"), null, "raw id rejected");
        eq(MusicFolders.pathFromDocId("primary:../x"), null, "dot-dot rejected");
        eq(MusicFolders.pathFromDocId("nocolon"), null, "no colon");
        eq(MusicFolders.pathFromDocId("home:Albums"), "/storage/emulated/0/Documents/Albums", "Documents (home) root");
        eq(MusicFolders.pathFromDocId("msf:1234"), null, "downloads-style id rejected");
        eq(MusicFolders.inside("/storage/emulated/0/Music/a", "/storage/emulated/0/Music"), true, "sub-folder inside");
        eq(MusicFolders.inside("/storage/emulated/0/Music", "/storage/emulated/0/Music"), true, "same folder inside");
        eq(MusicFolders.inside("/storage/emulated/0/Musical", "/storage/emulated/0/Music"), false, "prefix but other folder");
        eq(MusicFolders.inside("/storage/emulated/0/WhatsApp/Media", "/storage/emulated/0/Music"), false, "WhatsApp not inside");
        eq(MusicFolders.insideAny("/storage/1234-ABCD/Songs/x", new HashSet<>(List.of("/storage/emulated/0/Music", "/storage/1234-ABCD/Songs"))), true, "any of two");
        eq(MusicFolders.label("/storage/emulated/0/Music/Urdu"), "Music/Urdu", "label");
        eq(MusicFolders.label("/storage/1234-ABCD/Songs"), "SD card/Songs", "SD label");
        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
