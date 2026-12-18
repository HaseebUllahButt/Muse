package dev.player.updates;

import android.content.Context;
import android.os.SystemClock;

import dev.player.huddle.core.Files;
import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only a connected room member can offer a version. No phone can supply an address or a path. */
public final class NearbyUpdates implements Files.Source {
    private final Context app;
    private final String installed;
    private final File base;
    private final AtomicBoolean receiving = new AtomicBoolean();
    private long nextOffer, nextCheck;
    private int rotation;

    public NearbyUpdates(Context context) {
        app = context.getApplicationContext();
        int code = Updates.installed(app);
        installed = "v" + code / 1000000 + "." + code / 1000 % 1000 + "." + code % 1000;
        base = new File(app.getApplicationInfo().sourceDir);
    }

    private String available() {
        String ready = Updates.cached(app);
        if (ready != null && !Updates.staged(app, ready)) return ready;
        // A split installation needs several files. Never offer only its base.
        return app.getApplicationInfo().splitSourceDirs == null && !Updates.staged(app, installed) ? installed : "";
    }

    @Override public File find(String tag, String what) {
        if (!Files.UPDATE.equals(what) || !Updates.automatic(app) || Release.code(tag) == 0
                || !tag.equals(available())) return null;
        return tag.equals(installed) ? base : UpdateFile.file(app, tag);
    }

    public void tick(HostCore host, GuestCore guest) {
        long now = SystemClock.elapsedRealtime();
        if (now < nextCheck) return;
        nextCheck = now + 3000;
        if (!Updates.automatic(app)) return;
        String local = available();
        if (now >= nextOffer) {
            nextOffer = now + 15000;
            if (guest != null) guest.shareUpdate(local, this);
            if (host != null) for (var m : host.members) m.shareUpdate(local);
        }
        if (Files.busy() || receiving.get()) return;
        int current = Math.max(Release.code(installed), Release.code(local));
        if (guest != null && guest.localUpdateLink()) {
            String tag = guest.availableUpdate;
            if (Release.code(tag) > current)
                get(tag, dest -> guest.localUpdateLink() && guest.fetch(tag, Files.UPDATE, dest, null));
        } else if (host != null) {
            // Rotate after an unsuccessful offer so one bad peer cannot hold up the room.
            var candidates = new java.util.ArrayList<HostCore.Member>();
            for (var m : host.members) if (m.localUpdateLink()
                    && Release.code(m.availableUpdate) > current) candidates.add(m);
            if (candidates.isEmpty()) return;
            var m = candidates.get(Math.floorMod(rotation++, candidates.size()));
            String tag = m.availableUpdate;
            get(tag, dest -> host.fetchFrom(m, tag, Files.UPDATE, dest, null, () -> !m.localUpdateLink()));
        }
    }

    private void get(String tag, java.util.function.Predicate<File> fetch) {
        if (!receiving.compareAndSet(false, true)) return;
        nextCheck = SystemClock.elapsedRealtime() + 20000;
        Updates.receive(app, tag, fetch, () -> receiving.set(false));
    }
}
