package dev.player.playlists;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/** Reads the playlists other apps saved in the phone's MediaStore. Read-only; call off the main thread. */
public final class PhonePlaylists {
    private PhonePlaylists() {}

    @SuppressWarnings("deprecation")
    public static List<Playlist> read(Context c) {
        ArrayList<Playlist> out = new ArrayList<>();
        Uri lists = MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI;
        try (Cursor q = c.getContentResolver().query(lists,
                new String[] {MediaStore.Audio.Playlists._ID, MediaStore.Audio.Playlists.NAME,
                        MediaStore.Audio.Playlists.DATE_MODIFIED}, null, null, null)) {
            if (q == null) return out;
            while (q.moveToNext()) {
                String name = q.getString(1);
                Playlist p = new Playlist(q.getLong(0), name == null || name.isEmpty() ? "Playlist" : name, true);
                p.modified = q.getLong(2) * 1000;
                out.add(p);
            }
        } catch (RuntimeException e) {
            Log.w("Playlists", "cannot read phone playlists", e);
            return out;
        }
        for (Playlist p : out) {
            Uri members = MediaStore.Audio.Playlists.Members.getContentUri("external", p.id);
            try (Cursor q = c.getContentResolver().query(members,
                    new String[] {MediaStore.Audio.Playlists.Members.AUDIO_ID},
                    null, null, MediaStore.Audio.Playlists.Members.PLAY_ORDER)) {
                if (q != null) while (q.moveToNext()) p.songIds.add(q.getLong(0));
            } catch (RuntimeException e) {
                Log.w("Playlists", "cannot read members of " + p.name, e);
            }
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }
}
