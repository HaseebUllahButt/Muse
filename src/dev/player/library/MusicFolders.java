package dev.player.library;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.util.Log;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import dev.player.Prefs;

/**
 * The folders the user picked as "my music". Only songs inside them (and their sub-folders) are in the library.
 * Picking uses the system folder picker; the chosen tree is stored as an absolute path in Prefs.MUSIC_FOLDERS.
 */
public final class MusicFolders {
    private MusicFolders() {}

    /** Request code for the picker; MainActivity forwards the result to LibraryPages.onActivityResult. */
    public static final int REQ_PICK = 0x4C04;
    private static final String EXTERNAL = "com.android.externalstorage.documents";

    /** System folder picker, opened at the Music folder. */
    public static Intent pickIntent() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(EXTERNAL, "primary:Music"));
        return i;
    }

    /**
     * Handles the picker's answer: keeps read access, stores the folder's path and rescans. Returns false when
     * nothing usable was picked (for example a folder that is not on the phone storage or an SD card).
     */
    public static boolean handleResult(Context c, Intent data) {
        Uri tree = data == null ? null : data.getData();
        if (tree == null) return false;
        String path = null;
        try {
            if (EXTERNAL.equals(tree.getAuthority())) path = pathFromDocId(DocumentsContract.getTreeDocumentId(tree));
        } catch (RuntimeException e) {
            Log.w("MusicFolders", "bad tree uri " + tree, e);
        }
        if (path == null) return false;
        final String picked = path;
        try {
            c.getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException e) {
            Log.w("MusicFolders", "no persistable permission for " + tree, e); // the path still works for MediaStore
        }
        Set<String> set = new LinkedHashSet<>(get(c));
        // a new folder that already holds (or is held by) a chosen one replaces it
        set.removeIf(p -> inside(p, picked));
        boolean covered = false;
        for (String p : set) if (inside(path, p)) covered = true;
        if (!covered) set.add(path);
        Prefs.get(c).edit().putStringSet(Prefs.MUSIC_FOLDERS, set).apply();
        Library.get().reload(c, null);
        return true;
    }

    /** The chosen folders (absolute paths); empty when none is chosen yet. */
    public static Set<String> get(Context c) {
        return new LinkedHashSet<>(Prefs.get(c).getStringSet(Prefs.MUSIC_FOLDERS, Collections.emptySet()));
    }

    private static android.content.SharedPreferences senders(Context c) {
        return c.getSharedPreferences("shared_music_senders", Context.MODE_PRIVATE);
    }

    static String sender(Context c, String folder) {
        return senders(c).getString(SharedSender.key(folder), "");
    }

    /** Called on the single song save worker. Keep a different phone out of an existing sender's folder. */
    public static String senderFolder(Context c, String base, String tag) {
        android.content.SharedPreferences store = senders(c);
        String name = SharedSender.directory(base, tag, key -> store.getString(key, null));
        store.edit().putString(SharedSender.key(name), tag).apply();
        return name;
    }

    public static boolean receivedFolder(Context c, String path) {
        return c.getSharedPreferences("huddle", Context.MODE_PRIVATE).getBoolean("received:" + path, false);
    }

    /** Include the sender even if a parent folder already covers the new song. */
    public static void includeReceived(Context c, String path) {
        c.getSharedPreferences("huddle", Context.MODE_PRIVATE).edit().putBoolean("received:" + path, true).apply();
        includePath(c, path);
    }

    /** Group playlists already provide the Shared songs view. Include the media files only once. */
    public static void includePath(Context c, String path) {
        Set<String> folders = get(c);
        if (insideAny(path, folders)) return;
        folders.add(path);
        Prefs.get(c).edit().putStringSet(Prefs.MUSIC_FOLDERS, folders).apply();
    }

    /** True once at least one folder is chosen. */
    public static boolean isChosen(Context c) { return !get(c).isEmpty(); }

    /** Forgets a folder (and its kept permission) and rescans. */
    public static void remove(Context c, String path) {
        Set<String> set = get(c);
        if (!set.remove(path)) return;
        Prefs.get(c).edit().putStringSet(Prefs.MUSIC_FOLDERS, set).apply();
        ContentResolver cr = c.getContentResolver();
        for (UriPermission p : cr.getPersistedUriPermissions()) {
            try {
                Uri u = p.getUri();
                if (EXTERNAL.equals(u.getAuthority()) && path.equals(pathFromDocId(DocumentsContract.getTreeDocumentId(u))))
                    cr.releasePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException ignored) { }
        }
        Library.get().reload(c, null);
    }

    private static String primary;

    /** Phone storage for this user: /storage/emulated/0, or another number in a work profile or private space. */
    public static String primaryRoot() {
        String p = primary;
        if (p != null) return p;
        try {
            java.io.File f = Environment.getExternalStorageDirectory();
            p = f == null ? null : f.getAbsolutePath();
        } catch (RuntimeException e) {
            p = null; // laptop tests run without Android
        }
        if (p == null || p.isEmpty()) p = "/storage/emulated/0";
        primary = p;
        return p;
    }

    /**
     * "primary:Music/x" -> /storage/emulated/0/Music/x, "1234-ABCD:dir" -> /storage/1234-ABCD/dir, "primary:" -> the
     * storage root. Null for ids that are not a volume path.
     */
    public static String pathFromDocId(String docId) {
        if (docId == null) return null;
        int colon = docId.indexOf(':');
        if (colon <= 0) return null;
        String vol = docId.substring(0, colon), rel = docId.substring(colon + 1);
        if (rel.contains("..") || rel.startsWith("/")) return null;
        String base;
        if ("primary".equalsIgnoreCase(vol)) base = primaryRoot();
        else if ("home".equalsIgnoreCase(vol)) base = primaryRoot() + "/Documents";
        else if (vol.matches("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f]{8,16}")) base = "/storage/" + vol;
        else return null;
        while (rel.startsWith("/")) rel = rel.substring(1);
        while (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
        return rel.isEmpty() ? base : base + "/" + rel;
    }

    /** True if path is folder itself or below it. */
    public static boolean inside(String path, String folder) {
        if (path == null || folder == null || folder.isEmpty()) return false;
        String f = folder.endsWith("/") && folder.length() > 1 ? folder.substring(0, folder.length() - 1) : folder;
        return path.equals(f) || path.startsWith(f + "/") || f.equals("/");
    }

    /** True if path is inside any of the folders. */
    public static boolean insideAny(String path, Set<String> folders) {
        for (String f : folders) if (inside(path, f)) return true;
        return false;
    }

    // Recorder and chat app name formats only: a number follows the word, so "Call Me Maybe" or "Recording Angel" stay.
    private static final Pattern RECORDING = Pattern.compile(
            "(aud|ptt|vid)-[0-9]{4}.*|"
            + "(rec|call|voice|recording)[ _-]?[0-9].*|"
            + "voice[ _-]?(note|message|recording)s?[ _-]?[0-9].*|"
            + "call recording.*|(call with|call from) .*[0-9]{4}.*");
    // Folders that recorder and chat apps make for voice notes and calls. Other folder names never hide songs.
    private static final String[] JUNK_FOLDERS = {"voice notes", "voicenotes", "voice_notes", "whatsapp voice notes",
            "voice recordings", "sound_recorder", "call_rec"};

    /**
     * True for files that are never music: voice notes, call recordings and chat audio, judged by recorder name
     * formats (AUD-2024..., PTT-2024..., REC_2024..., Call_0300...) and recorder folders.
     */
    public static boolean isJunk(String path) {
        if (path == null) return true;
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        // Every recorder name format starts with one of these letters. The full check is slow on a big library.
        if (slash + 1 < lower.length() && "apvrc".indexOf(lower.charAt(slash + 1)) >= 0
                && RECORDING.matcher(lower.substring(slash + 1)).matches()) return true;
        String[] parts = lower.substring(0, Math.max(0, slash)).split("/");
        for (String part : parts) {
            if (part.isEmpty()) continue;
            for (String j : JUNK_FOLDERS) if (part.equals(j)) return true;
            if (part.startsWith("call recording") || part.startsWith("voice recorder")) return true;
        }
        return false;
    }

    /** Short label for a folder path: "Music", "Music/Urdu", "SD card/Songs". */
    public static String label(String path) {
        String root = primaryRoot();
        if (path.equals(root)) return "Phone storage";
        if (path.startsWith(root + "/")) return path.substring(root.length() + 1);
        if (path.startsWith("/storage/")) {
            String rest = path.substring("/storage/".length());
            int s = rest.indexOf('/');
            return s < 0 ? "SD card" : "SD card/" + rest.substring(s + 1);
        }
        return path;
    }
}
