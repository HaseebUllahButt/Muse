package dev.player.huddle.core;

/** What other phones need to know about a song before they get the file. */
public final class TrackInfo {
    public final String key, title, artist, album, ext;
    public final int durationMs;
    public final long size;
    public final boolean hasLrc, extras;
    public final String sharedBy, senderTag;

    public TrackInfo(String key, String title, String artist, String album, String ext, int durationMs,
                     long size, boolean hasLrc) {
        this(key, title, artist, album, ext, durationMs, size, hasLrc, "", "", true);
    }

    private TrackInfo(String key, String title, String artist, String album, String ext, int durationMs,
                      long size, boolean hasLrc, String sharedBy, String senderTag, boolean extras) {
        this.extras = extras;
        this.senderTag = senderTag;
        this.sharedBy = sharedBy;
        this.key = key; this.title = title; this.artist = artist; this.album = album; this.ext = ext;
        this.durationMs = durationMs; this.size = size; this.hasLrc = hasLrc;
    }

    public TrackInfo fromPerson(String name) {
        return fromPerson(name, "");
    }

    public TrackInfo fromPerson(String name, String tag) {
        return new TrackInfo(key, title, artist, album, ext, durationMs, size, hasLrc, name, tag, extras);
    }

    /** Same file gives the same key on every phone. */
    public static String keyFor(long size, int durationMs, String title, String artist) {
        int h = (title + "\u0001" + artist).hashCode();
        return Long.toString(size, 36) + "-" + Integer.toString(durationMs / 100, 36) + "-" + Integer.toHexString(h);
    }

    public Msg into(Msg m) {
        return m.put("key", key).put("title", title).put("artist", artist).put("album", album).put("ext", ext)
                .put("dur", durationMs).put("size", size).put("lrc", hasLrc).put("extras", extras).put("by", sharedBy).put("sender", senderTag);
    }

    public static TrackInfo from(Msg m) {
        if (m.str("key").isEmpty()) return null;
        return new TrackInfo(m.str("key"), m.str("title"), m.str("artist"), m.str("album"), m.str("ext"),
                m.integer("dur"), m.lng("size"), m.bool("lrc"), m.str("by"), m.str("sender"), m.bool("extras"));
    }

    @Override public String toString() { return artist + " - " + title; }
}
