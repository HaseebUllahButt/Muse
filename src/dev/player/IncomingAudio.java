package dev.player;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import dev.player.library.Library;
import dev.player.library.Song;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Copy a temporary read grant while it is valid. The sender never chooses a local path. */
final class IncomingAudio {
    private static final java.util.concurrent.ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long LIMIT = 256L * 1024 * 1024;
    private static volatile int request;
    private static boolean cleaned;

    static boolean accepts(Intent i) {
        return Intent.ACTION_VIEW.equals(i.getAction()) || Intent.ACTION_SEND.equals(i.getAction());
    }

    private static Uri source(Intent i) {
        if (Intent.ACTION_VIEW.equals(i.getAction())) return i.getData();
        Object stream = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (stream instanceof Uri) return (Uri) stream;
        var clip = i.getClipData();
        return clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getUri();
    }

    static void open(Context context, Intent i, Consumer<Song> done) {
        int ticket = ++request;
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            File file = null;
            try {
                Uri uri = source(i);
                if (uri == null || !"content".equals(uri.getScheme())) throw new IOException();
                ContentResolver resolver = app.getContentResolver();
                String name = name(resolver, uri);
                File dir = new File(app.getCacheDir(), "incoming");
                dir.mkdirs();
                if (!cleaned) {
                    File[] old = dir.listFiles();
                    if (old != null) for (File f : old) f.delete();
                    cleaned = true;
                }
                String ext = name.substring(name.lastIndexOf('.') + 1);
                file = File.createTempFile("clip-", ext.matches("[a-zA-Z0-9]{1,6}") ? "." + ext : ".audio", dir);
                try (var in = resolver.openInputStream(uri); var out = new FileOutputStream(file)) {
                    if (in == null) throw new IOException();
                    byte[] buf = new byte[65536];
                    long size = 0;
                    for (int n; (n = in.read(buf)) != -1;) {
                        if (ticket != request || (size += n) > LIMIT) throw new IOException();
                        out.write(buf, 0, n);
                    }
                }
                var meta = new MediaMetadataRetriever();
                int duration;
                try {
                    meta.setDataSource(file.getPath());
                    if (!"yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)))
                        throw new IOException();
                    String ms = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    duration = ms == null ? 0 : Integer.parseInt(ms);
                } finally { meta.release(); }
                Song song = Song.preview(Long.MIN_VALUE + ticket, file, name, duration);
                MAIN.post(() -> {
                    Runnable deliver = () -> {
                        if (ticket == request) done.accept(song);
                        else discard(song);
                    };
                    // The previous queue must be ready before the preview takes its place.
                    if (Library.hasPermission(app) && !Library.get().isLoaded()) Library.get().load(app, deliver);
                    else deliver.run();
                });
            } catch (IOException | RuntimeException e) {
                if (file != null) file.delete();
                MAIN.post(() -> { if (ticket == request) done.accept(null); });
            }
        });
    }

    static void discard(Song song) {
        if (song != null) IO.execute(() -> new File(song.path).delete());
    }

    private static String name(ContentResolver resolver, Uri uri) {
        try (var c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty() && name.length() <= 255) return name.trim();
            }
        } catch (RuntimeException ignored) {}
        return "Shared audio";
    }
}
