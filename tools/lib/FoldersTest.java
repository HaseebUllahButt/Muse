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
        String M = "/storage/emulated/0/Music/";
        eq(MusicFolders.isJunk(M + "AUD-20261209-WA0003.opus"), true, "WhatsApp AUD- file");
        eq(MusicFolders.isJunk(M + "ptt-2024.ogg"), true, "PTT- lower case");
        eq(MusicFolders.isJunk(M + "Recording_12.m4a"), true, "REC prefix");
        eq(MusicFolders.isJunk(M + "Call with Ali_240101_1200.m4a"), true, "Call with, dated");
        eq(MusicFolders.isJunk(M + "Call With Me.mp3"), false, "song 'Call With Me' kept");
        eq(MusicFolders.isJunk(M + "Voice 001.m4a"), true, "Voice prefix");
        eq(MusicFolders.isJunk(M + "VID-2024.mp4"), true, "VID- prefix");
        eq(MusicFolders.isJunk("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/202449/x.opus"), true, "WhatsApp voice notes folder");
        eq(MusicFolders.isJunk("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/AUD-20240101-WA0001.mp3"), true, "WhatsApp audio file");
        eq(MusicFolders.isJunk(M + "WhatsApp Songs/Song.mp3"), false, "folder named WhatsApp kept");
        eq(MusicFolders.isJunk(M + "Voice Notes/x.mp3"), true, "Voice Notes folder");
        eq(MusicFolders.isJunk(M + "Recordings/x.mp3"), false, "Recordings folder kept");
        eq(MusicFolders.isJunk(M + "Call/x.mp3"), false, "Call folder kept");
        eq(MusicFolders.isJunk(M + "Telegram/Telegram Audio/x.mp3"), false, "Telegram Audio songs kept");
        eq(MusicFolders.isJunk("/storage/emulated/0/Recordings/Voice Recorder/Interview.m4a"), true, "Voice Recorder folder");
        eq(MusicFolders.isJunk("/storage/emulated/0/Recordings/Call/Call recording Ali_240101_120000.m4a"), true, "Samsung call recording");
        eq(MusicFolders.isJunk(M + "Call_Me_Maybe.mp3"), false, "song 'Call_Me_Maybe' kept");
        eq(MusicFolders.isJunk(M + "Call_20240101_120000.m4a"), true, "Call_ dated recorder file");
        eq(MusicFolders.isJunk(M + "Recording Angel.mp3"), false, "song 'Recording Angel' kept");
        eq(MusicFolders.isJunk(M + "Noor Jehan/Chandni Raatein.mp3"), false, "real song kept");
        eq(MusicFolders.isJunk(M + "Urdu/Recently Played Hits/x.mp3"), false, "word REC inside a folder name is fine");
        eq(MusicFolders.isJunk(M + "Calling You.mp3"), false, "song 'Calling You' kept");
        eq(MusicFolders.isJunk(M + "Call Me Maybe.mp3"), false, "song 'Call Me Maybe' kept");
        eq(MusicFolders.isJunk(M + "Reckless.mp3"), false, "song 'Reckless' kept");
        eq(MusicFolders.isJunk(M + "Voice of the Heart.mp3"), false, "song 'Voice of the Heart' kept");
        eq(MusicFolders.isJunk(M + "REC_20240101_1200.m4a"), true, "REC_ recorder file");
        eq(MusicFolders.isJunk(M + "Rec 004.m4a"), true, "Rec 004");
        eq(MusicFolders.isJunk(M + "call_0300123.amr"), true, "call_ recorder file");
        eq(MusicFolders.isJunk(M + "Call recording Ali 2024.mp3"), true, "Call recording");
        eq(MusicFolders.isJunk(M + "Voice 001.m4a"), true, "Voice 001");
        eq(MusicFolders.isJunk(M + "voice_note_12.ogg"), true, "voice_note");
        eq(MusicFolders.isJunk(M + "Pop/Records Vol 1/Song.mp3"), false, "Records folder kept");
        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
