package dev.player.huddle;

import dev.player.huddle.core.Msg;
import dev.player.huddle.core.TrackInfo;

/** Saved songs keep the ID of the original file. */
public final class SongMatchTest {
    public static void main(String[] args) {
        String id = TrackInfo.keyFor(34567890, 193405, "Song", "Artist");
        if (!SongMatch.validId(id) || SongMatch.validId("not/a/song")
                || SongMatch.localId(7, 1000).equals(SongMatch.localId(7, 2000)))
            throw new AssertionError("saved song ID");
        TrackInfo sent = new TrackInfo("key", "Song", "Artist", "", "flac", 200000, 4096, false)
                .fromPerson("Haseeb", "example-sender");
        TrackInfo received = TrackInfo.from(sent.into(new Msg("track")));
        if (!received.sharedBy.equals("Haseeb") || !received.senderTag.equals("example-sender")) throw new AssertionError("sender");
        if (!TrackInfo.from(new Msg("track").put("key", "old")).senderTag.isEmpty())
            throw new AssertionError("legacy sender");
        System.out.println("Saved song ID and sender name passed");
    }
}
