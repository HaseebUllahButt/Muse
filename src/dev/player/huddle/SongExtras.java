package dev.player.huddle;

import android.content.Context;
import android.graphics.Bitmap;

import dev.player.huddle.core.Diag;
import dev.player.huddle.core.TrackInfo;
import dev.player.library.ArtLoader;
import dev.player.library.Song;
import dev.player.lyrics.Lyrics;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Missing details can travel separately, even when both phones already have the audio. Worker only. */
public final class SongExtras {
    private final Context app;
    private final ArtLoader art;
    private final File folder;

    SongExtras(Context app, File folder) {
        this.app = app;
        this.folder = folder;
        art = ArtLoader.get(app);
    }

    public byte[] cover(Song song) {
        Bitmap b = art.loadNow(song, 720);
        if (b == null) return null;
        int longest = Math.max(b.getWidth(), b.getHeight());
        if (longest > 720) b = Bitmap.createScaledBitmap(b, Math.max(1, b.getWidth() * 720 / longest),
                Math.max(1, b.getHeight() * 720 / longest), true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        return b.compress(Bitmap.CompressFormat.JPEG, 88, out) ? out.toByteArray() : null;
    }

    public String lyrics(Song song) { return Lyrics.sharedText(app, song); }

    File serve(Song song, String what) {
        try {
            byte[] bytes;
            if ("cover".equals(what)) bytes = cover(song);
            else if ("lyrics".equals(what)) {
                String text = lyrics(song);
                if (text == null) return null;
                bytes = text.getBytes(StandardCharsets.UTF_8);
            } else return null;
            if (bytes == null || bytes.length == 0 || bytes.length > (1 << 20)) return null;
            // A content name keeps concurrent transfers from changing a file under a reader.
            File dest = new File(folder, java.util.UUID.nameUUIDFromBytes(bytes) + "." + what);
            if (!dest.exists()) {
                File part = File.createTempFile("extras", ".part", folder);
                try {
                    Files.write(part.toPath(), bytes);
                    if (!part.renameTo(dest)) return null;
                } finally { part.delete(); }
            }
            return dest;
        } catch (IOException | RuntimeException e) { return null; }
    }

    interface Fetch { boolean get(String what, File dest); }

    boolean fill(TrackInfo track, Song song, Fetch get) {
        if (!track.extras && !track.hasLrc) return false;
        boolean changed = false;
        try {
            File tmp = File.createTempFile("details", ".part", folder);
            try {
                var local = dev.player.lyrics.LrcParser.parse(lyrics(song));
                if ((local == null || !local.synced) && get.get(track.extras ? "lyrics" : "lrc", tmp)) {
                    changed = Lyrics.acceptShared(app, song, new String(Files.readAllBytes(tmp.toPath()), StandardCharsets.UTF_8));
                    if (changed) Diag.log("sharing", "received lyrics");
                }
                if (track.extras && art.loadNow(song, 720) == null && get.get("cover", tmp)
                        && art.acceptShared(song, Files.readAllBytes(tmp.toPath()))) {
                    changed = true;
                    Diag.log("sharing", "received cover");
                }
            } finally { tmp.delete(); }
        } catch (IOException | RuntimeException e) { Diag.log("sharing", "details unavailable"); }
        return changed;
    }
}
